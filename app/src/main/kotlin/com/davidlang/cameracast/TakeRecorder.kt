package com.davidlang.cameracast

import android.content.Context
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class TakeSpec(
    val size: FrameSize,
    val fps: Int,
    val rotationDegrees: Int,
    val codec: String,
    val bitrateMode: String,
    val customMbps: Double,
    val rateControl: String,
    val audioKbps: Int,
    val mic: Boolean,
    val base: String,
    val stamp: String,
    val splitGb: Double,
    val latitude: Double?,
    val longitude: Double?,
    val lens: String,
    val wallMs: Long,
    val startOfDayUs: Long,
    val paddingEncoders: Set<String>,
    val pcmRate: Int = Chirp.SAMPLE_RATE,
    val pcmChannels: Int = 1,
    val usbAudio: Boolean = false,
    val chirpInTrack: Boolean = true,
    val movieDeviceId: Int = 0,
    val extraMics: List<ExtraMic> = emptyList(),
    val saveTemperatures: Boolean = false,
    val temperatureWidth: Int = 0,
    val temperatureHeight: Int = 0,
)

/**
 * One encoder pair writing fragmented MP4 straight into the Gallery file.
 * Pause is one black frame and one silent frame with a timestamp gap, unless this
 * encoder is already known to pad, in which case the next part starts on resume.
 */
class TakeRecorder(
    private val context: Context,
    private val onPaddingEncoder: (String) -> Unit,
    private val onPartUri: (String) -> Unit,
    private val onNextSpec: (TakeSpec) -> TakeSpec,
    private val endOfTake: () -> TakeEnd?,
    private val onMicEvent: (MicEvent) -> Unit = {},
    var pcmTap: ((ShortArray, Int, Int) -> Unit)? = null,
) {
    private val frameUs: Long
        get() = 1_000_000L / fps.coerceAtLeast(1)
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var fan: FrameFan? = null
    private var spec: TakeSpec? = null
    private var fps = 30
    private var video: MediaCodec? = null
    private var audio: MediaCodec? = null
    private var movie: MovieFile? = null
    private var mux: FragmentedMp4? = null
    private var partNumber = 1
    private var partLimit = Long.MAX_VALUE
    private var published = false
    private var encoder = ""
    private var resolvedCodec = "h264"
    private var videoBps = 0
    private var audioBps = 128_000
    private var tool = "avc (H.264)"
    private var videoOrdinal = 0L
    private var videoShift = 0L
    private var audioSamples = 0L
    private var audioShift = 0L
    private var dropKick = true
    private var awaitSync = true
    private var videoReady = false
    private var audioReady = false
    private var muxLive = false
    private var videoCsd = ByteArray(0)
    private var audioCsd = ByteArray(0)
    private var audioDelay = 1024
    private val earlyVideo = ArrayDeque<Triple<ByteArray, Long, Boolean>>()
    private val earlyAudio = ArrayDeque<Pair<ByteArray, Long>>()
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    @Volatile private var audioRun = false
    @Volatile private var externalPcm = false
    @Volatile private var externalHeard = false
    @Volatile private var chirpSearch = true
    private var micFellBack = false
    private var extraRecorder: ExtraMicRecorder? = null
    private var extraFiles: List<OtioMicFile> = emptyList()
    @Volatile private var pcmRate = Chirp.SAMPLE_RATE
    @Volatile private var pcmChannels = 1
    @Volatile private var audioHold = false
    @Volatile private var lastVideoNs = 0L
    private val pcmQueue = ArrayDeque<ShortArray>()
    private val pendingAudio = ArrayDeque<Pair<ByteArray, Long>>()
    private var pauseSplit = false
    private var inFilePause = false
    private var pauseStartNs = 0L
    private var pauseFramePending = false
    private var pauseVideoReady = false
    private var pauseAudioReady = false
    private var pauseSilencePending = false
    private var pauseSkipAudio = 0
    private var audioFed = 0
    private var audioAccepted = 0
    private var pauseFrameBytes = -1
    private var pauseUsSeen = -1L
    private var shiftAfterPauseFrame = false
    private var pendingPauseUs = 0L
    private var ending = false
    private var rolling = false
    private var finishing = false
    private var closedPart = false
    private var nextStartUs = 0L
    private var gapForNext = 0L
    private var lostForNext = false
    private var lostReason: String? = null
    private val records = ArrayList<PartRecord>()
    private var current: PartRecord? = null
    private var lastSettings = ""
    private var markOffsetMs = 0L
    private var markNoted = false
    private var micSearch = false
    private val heard = ShortArray(8 * Chirp.SAMPLE_RATE)
    private var heardCount = 0
    private var expectedHeard = -1
    private var lastVideoPts = 0L
    private var lastAudioPts = 0L
    private var openingFile = false
    private var resumePending = false
    private var partClosedForPause = false
    private var startLatch: CountDownLatch? = null
    @Volatile private var acceptStart = true
    private var doneCallback: ((Boolean) -> Unit)? = null
    private val sync = Any()
    @Volatile private var temperatureAccept = false
    private var tempGen = 0
    private var tempPausing = false
    private var tempOpen = false
    private var tempSink: TemperatureSink? = null
    private var tempName = ""
    private var tempSerial = 0
    private var tempWidth = 0
    private var tempHeight = 0
    private var tempFrameCount = 0L
    private var tempCursorUs = 0L
    private var tempPendingGapUs = 0L
    private var tempSpanLive = false
    private var tempSpanStartFrame = 0L
    private var tempSpanStartUs = 0L
    private var tempSpanRate = 25
    private val tempSpans = ArrayList<TempSpan>()

    fun start(draw: FrameFan, take: TakeSpec): Boolean {
        fan = draw
        spec = take
        fps = take.fps.coerceAtLeast(1)
        nextStartUs = take.startOfDayUs
        val worker = HandlerThread("CameraCastMux")
        worker.start()
        thread = worker
        val loop = Handler(worker.looper)
        handler = loop
        acceptStart = true
        val latch = CountDownLatch(1)
        startLatch = latch
        loop.post {
            try {
                beginEncoders(take)
            } catch (_: Exception) {
                latch.countDown()
            }
        }
        loop.postDelayed({ latch.countDown() }, 3_000)
        latch.await(4, TimeUnit.SECONDS)
        if (!muxLive) acceptStart = false
        return muxLive
    }

    fun holdForPause(): Boolean {
        if (endOfTake() != TakeEnd.Pause) return false
        val take = spec ?: return false
        val known = encoder.isNotEmpty() && encoder in take.paddingEncoders
        val loop = handler ?: return known
        val latch = CountDownLatch(1)
        var split = known
        loop.post {
            if (endOfTake() != TakeEnd.Pause) {
                split = false
                latch.countDown()
                return@post
            }
            holdTemperatures()
            audioHold = true
            extraRecorder?.hold()
            dropQueuedPcm()
            split = if (known) {
                pauseSplit = true
                inFilePause = false
                fan?.setEncoderHold(true)
                beginEnd(rollAfter = false, finishAfter = false, pauseAfter = true)
                true
            } else {
                inFilePause = true
                pauseStartNs = System.nanoTime()
                pauseFramePending = true
                pauseVideoReady = false
                pauseAudioReady = false
                pauseSilencePending = true
                pauseFrameBytes = -1
                fan?.blackThenHold()
                pauseSkipAudio = (audioFed - audioAccepted).coerceAtLeast(0)
                feedSilence()
                false
            }
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        return split
    }

    fun resumeAfterPause(pauseUs: Long) {
        val loop = handler ?: return
        val latch = CountDownLatch(1)
        loop.post {
            val gap = pauseUs.coerceAtLeast(0L)
            extraRecorder?.resume(gap)
            resumeTemperatures(gap)
            if (pauseSplit || partClosedForPause) {
                pauseSplit = false
                gapForNext = gap
                lostForNext = false
                audioHold = false
                fan?.setEncoderHold(false)
                val take = spec
                if (ending) {
                    resumePending = true
                } else if (take != null) {
                    partClosedForPause = false
                    beginEncoders(take)
                }
            } else if (overPauseBudget(gap)) {
                inFilePause = false
                audioHold = false
                fan?.setEncoderHold(false)
                rememberAndRoll(gap)
            } else {
                pendingPauseUs = gap
                pauseUsSeen = gap
                if (pauseFramePending) {
                    shiftAfterPauseFrame = true
                } else {
                    applyPauseShift(gap)
                    inFilePause = false
                }
                audioHold = false
                fan?.setEncoderHold(false)
            }
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    fun beginReopen() {
        fan?.setCoverBlack(true, fps)
    }

    fun endReopen() {
        fan?.setCoverBlack(false, fps)
    }

    /** Different picture size. Audio is queued across the new part; the timeline has no gap. */
    fun rollForSize(next: TakeSpec) {
        if (endOfTake() != TakeEnd.Switch) return
        val loop = handler ?: return
        val latch = CountDownLatch(1)
        loop.post {
            if (endOfTake() != TakeEnd.Switch) {
                latch.countDown()
                return@post
            }
            spec = next
            syncTemperature(next)
            gapForNext = 0L
            lostForNext = false
            beginEnd(rollAfter = true, finishAfter = false, pauseAfter = false)
            latch.countDown()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
    }

    /** A 90° or 270° turn cannot stay upright in this coded size, so the next part starts. */
    fun rollForOrientation(next: TakeSpec) {
        val loop = handler ?: return
        loop.post {
            if (finishing) return@post
            spec = next
            if (ending) return@post
            gapForNext = 0L
            lostForNext = false
            beginEnd(rollAfter = true, finishAfter = false, pauseAfter = false)
        }
    }

    /** Same-size lens change stays in this part and records the new settings note. */
    fun markSettings(next: TakeSpec) {
        val loop = handler ?: return
        loop.post {
            val previous = spec
            spec = next
            syncTemperature(next)
            if (previous != null && previous.usbAudio != next.usbAudio) useExternalPcm(next.usbAudio)
            val note = settingsMarker(
                videoBps,
                autoBitrateMode(next.bitrateMode),
                next.rateControl,
                tool,
                next.lens,
                audioBps,
            )
            if (note == lastSettings) return@post
            lastSettings = note
            current?.markers?.add(OtioMarker(videoOrdinal.coerceAtLeast(0L), note))
        }
    }

    fun rollForLimit() {
        handler?.post {
            if (ending || finishing) return@post
            val file = movie ?: return@post
            if (file.out.position() < partLimit) return@post
            gapForNext = 0L
            lostForNext = false
            beginEnd(rollAfter = true, finishAfter = false, pauseAfter = false)
        }
    }

    fun noteMark(offsetMs: Long) {
        markOffsetMs = offsetMs.coerceAtLeast(0L)
        markNoted = true
        synchronized(sync) {
            if (expectedHeard < 0) expectedHeard = heardCount
        }
        val take = spec ?: return
        if (take.usbAudio) {
            if (audioThread == null) startAudio(take, digital = false)
            return
        }
        if (!take.mic && audioThread == null) startAudio(take, digital = true)
    }

    /** USB packets, or the phone microphone, without mixing the chirp into a USB track. */
    /** One temperature plane. Ignored while paused and when this stretch is not saving them. */
    fun offerTemperature(samples: ShortArray) {
        if (!temperatureAccept || samples.isEmpty()) return
        val gen = tempGen
        val copy = samples.copyOf()
        val loop = handler ?: return
        loop.post {
            if (gen != tempGen || !temperatureAccept) return@post
            writeTemperature(copy)
        }
    }

    fun offerExternalPcm(frame: ShortArray) {
        if (!externalPcm || frame.isEmpty()) return
        externalHeard = true
        if (!audioHold) pcmTap?.invoke(frame, pcmRate, pcmChannels)
        synchronized(sync) {
            if (!audioHold && keepMicFrame(pcmQueue.size)) pcmQueue.add(frame)
        }
    }

    fun offerExtraUsb(frame: ShortArray, channels: Int, rate: Int) {
        extraRecorder?.offerUsb(frame, channels, rate)
    }

    fun endExtraUsb() {
        extraRecorder?.endUsb()
    }

    fun useExternalPcm(on: Boolean) {
        externalPcm = on
        if (on) {
            externalHeard = false
            micSearch = false
            chirpSearch = false
            releaseMic()
            return
        }
        val take = spec
        chirpSearch = take?.chirpInTrack != false || micFellBack
        micSearch = take?.mic == true && chirpSearch
        if (take?.mic == true) ensureMic()
    }

    fun audioRate(): Int = pcmRate

    fun audioChannelCount(): Int = pcmChannels

    fun finish(done: (Boolean) -> Unit) {
        val loop = handler ?: run {
            done(false)
            return
        }
        doneCallback = done
        loop.post {
            if (endOfTake() != TakeEnd.Finish) {
                val callback = doneCallback
                doneCallback = null
                callback?.invoke(false)
                return@post
            }
            coverPauseForSeal(stopping = true)
            finishing = true
            beginEnd(rollAfter = false, finishAfter = true, pauseAfter = false)
        }
    }

    fun abort() {
        acceptStart = false
        val loop = handler ?: return
        val latch = CountDownLatch(1)
        loop.post {
            finishing = false
            try {
                coverPauseForSeal(stopping = true)
                mux?.checkpoint()
                movie?.force()
            } catch (_: Exception) {
            }
            releaseCodecs()
            movie?.close()
            stopAudio()
            finishTemperatures(keep = false)
            latch.countDown()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
        thread?.quitSafely()
        handler = null
    }

    fun videoBitrate(): Int = videoBps

    fun encoderName(): String = encoder

    private fun beginEncoders(take: TakeSpec) {
        syncTemperature(take)
        val offered = listHardwareEncoders()
        resolvedCodec = codecOrDefault(take.codec, offered)
        val choice = offered.firstOrNull { it.codec == resolvedCodec }
        val mime = videoMime(resolvedCodec)
        encoder = choice?.name ?: ""
        if (choice != null && !encoderSupportsSize(choice.name, mime, take.size.width, take.size.height) && resolvedCodec != "h264") {
            resolvedCodec = "h264"
            encoder = offered.firstOrNull { it.codec == "h264" }?.name ?: ""
        }
        val bounds = if (encoder.isNotEmpty()) bitrateRange(encoder, videoMime(resolvedCodec)) else 500_000 to 80_000_000
        val auto = autoVideoBitrate(take.size.width, take.size.height, fps)
        videoBps = chooseVideoBitrate(auto, take.bitrateMode, take.customMbps, bounds.first, bounds.second)
        audioBps = chooseAudioBitrate(take.audioKbps)
        tool = encodingTool(encoder.ifEmpty { codecLabel(resolvedCodec) }, resolvedCodec)
        videoReady = false
        audioReady = false
        lastVideoNs = 0L
        pendingAudio.clear()
        val codec = createVideo(resolvedCodec, encoder)
        video = codec
        codec.setCallback(videoCallback())
        if (!configureVideo(codec, videoMime(resolvedCodec), take)) {
            startLatch?.countDown()
            return
        }
        val surface = codec.createInputSurface()
        codec.start()
        fan?.attachEncoder(surface, take.size.width, take.size.height)
        dropKick = true
        awaitSync = true
        fan?.renderBlackOnce()
        val audioCodec = MediaCodec.createEncoderByType("audio/mp4a-latm")
        audio = audioCodec
        audioCodec.setCallback(audioCallback())
        val nextRate = take.pcmRate.coerceAtLeast(1)
        val nextChannels = take.pcmChannels.coerceIn(1, 2)
        if (nextRate != pcmRate || nextChannels != pcmChannels) dropQueuedPcm()
        pcmRate = nextRate
        pcmChannels = nextChannels
        externalPcm = take.usbAudio
        if (!take.usbAudio) externalHeard = false
        chirpSearch = (take.chirpInTrack || micFellBack) && !take.usbAudio
        if (take.usbAudio) releaseMic() else if (take.mic) ensureMic()
        ensureExtras(take)
        val format = MediaFormat.createAudioFormat("audio/mp4a-latm", pcmRate, pcmChannels)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, audioBps)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        audioCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioCodec.start()
        if ((take.mic || take.usbAudio) && audioThread == null) startAudio(take, digital = false)
    }

    private fun maybeOpenFile() {
        if (!acceptStart || muxLive || openingFile || !videoReady || !audioReady) return
        val take = spec ?: return
        openingFile = true
        val opened = try {
            openFile(take, gapForNext, lostForNext, lostReason)
        } catch (_: Exception) {
            false
        }
        openingFile = false
        if (!opened) abandonEmpty(context, movie)
        startLatch?.countDown()
    }

    private fun configureVideo(codec: MediaCodec, mime: String, take: TakeSpec): Boolean {
        val format = videoFormat(mime, take, withMode = true)
        return try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            true
        } catch (_: Exception) {
            try {
                codec.configure(videoFormat(mime, take, withMode = false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun videoFormat(mime: String, take: TakeSpec, withMode: Boolean): MediaFormat {
        val format = MediaFormat.createVideoFormat(mime, take.size.width, take.size.height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        format.setInteger(MediaFormat.KEY_BIT_RATE, videoBps)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        if (withMode) format.setInteger(MediaFormat.KEY_BITRATE_MODE, rateMode(take.rateControl))
        return format
    }

    private fun createVideo(codec: String, name: String): MediaCodec {
        if (name.isNotEmpty()) {
            try {
                return MediaCodec.createByCodecName(name)
            } catch (_: Exception) {
            }
        }
        return try {
            MediaCodec.createEncoderByType(videoMime(codec))
        } catch (_: Exception) {
            MediaCodec.createEncoderByType("video/avc")
        }
    }

    private fun openFile(take: TakeSpec, gap: Long, lost: Boolean, reason: String?): Boolean {
        val name = partFileName(take.base, take.stamp, partNumber)
        val file = openMovie(context, name, take.wallMs) ?: return false
        movie = file
        published = false
        val fat = fatVolumeForPath(moviesDir().absolutePath, readMounts())
        partLimit = partByteLimit(take.splitGb, fat, Long.MAX_VALUE)
        val location = if (take.latitude != null && take.longitude != null) {
            take.latitude to take.longitude
        } else {
            null
        }
        val writer = FragmentedMp4(file.out)
        writer.configure(
            take.size.width,
            take.size.height,
            fps,
            take.rotationDegrees,
            resolvedCodec,
            videoConfig(resolvedCodec, videoCsd, null),
            audioCsd,
            audioDelay,
            pcmRate,
            tool,
            location,
            nextStartUs + gap,
            take.wallMs,
            audioChannels = pcmChannels,
        )
        writer.start()
        mux = writer
        muxLive = true
        videoShift = 0L
        audioShift = 0L
        restampEarly()
        lastVideoPts = 0L
        lastAudioPts = 0L
        val settings = settingsMarker(videoBps, autoBitrateMode(take.bitrateMode), take.rateControl, tool, take.lens, audioBps)
        val markers = ArrayList<OtioMarker>()
        if (settings != lastSettings) {
            markers.add(OtioMarker(0, settings))
            lastSettings = settings
        }
        current = PartRecord(
            name,
            file.uri?.toString(),
            nextStartUs + gap,
            gap,
            lost,
            reason,
            markers,
            fps,
        )
        nextStartUs += gap
        gapForNext = 0L
        lostForNext = false
        lostReason = null
        flushEarly()
        val uri = file.uri?.toString() ?: file.file?.absolutePath
        if (uri != null) onPartUri(uri)
        handler?.removeCallbacks(syncTick)
        handler?.postDelayed(syncTick, 1_000)
        handler?.postDelayed(publishTick, 1_000)
        partNumber += 1
        return true
    }

    private val syncTick = object : Runnable {
        override fun run() {
            val split = try {
                coverPauseForSeal(stopping = false)
            } catch (_: Exception) {
                false
            }
            if (split) return
            try {
                mux?.checkpoint()
                movie?.force()
            } catch (_: Exception) {
            }
            val file = movie
            if (file != null && file.out.position() >= partLimit && !ending && !finishing) {
                beginEnd(rollAfter = true, finishAfter = false, pauseAfter = false)
                return
            }
            handler?.postDelayed(this, 10_000)
        }
    }

    private val publishTick = Runnable {
        val file = movie ?: return@Runnable
        if (published) return@Runnable
        if (file.out.position() <= 0L) return@Runnable
        publishMovie(context, file, (mux?.mediaEndUs() ?: 0L) / 1000L)
        published = true
    }

    private fun flushEarly() {
        val writer = mux ?: return
        while (earlyVideo.isNotEmpty()) {
            val sample = earlyVideo.removeFirst()
            writer.writeVideo(sample.first, sample.second, sample.third)
            if (sample.second > lastVideoPts) lastVideoPts = sample.second
        }
        while (earlyAudio.isNotEmpty()) {
            val sample = earlyAudio.removeFirst()
            writer.writeAudio(sample.first, sample.second)
            if (sample.second > lastAudioPts) lastAudioPts = sample.second
        }
    }

    private fun videoCallback() = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val bytes = copyBuffer(codec.getOutputBuffer(index), info)
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                handler?.post { acceptVideo(bytes, key) }
            }
            codec.releaseOutputBuffer(index, false)
            if (eos) handler?.post { noteEos(video = true) }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = Unit

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            val csd0 = copy(format.getByteBuffer("csd-0"))
            val csd1 = copy(format.getByteBuffer("csd-1"))
            handler?.post {
                if (csd0.isNotEmpty()) videoCsd = videoConfig(resolvedCodec, csd0, csd1)
                videoReady = videoCsd.isNotEmpty() || resolvedCodec == "av1"
                maybeOpenFile()
            }
        }
    }

    private fun audioCallback() = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            handler?.post { feedQueuedPcm(codec, index) }
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val bytes = copyBuffer(codec.getOutputBuffer(index), info)
                handler?.post { acceptAudio(bytes) }
            }
            codec.releaseOutputBuffer(index, false)
            if (eos) handler?.post { noteEos(video = false) }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = Unit

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            val csd = copy(format.getByteBuffer("csd-0"))
            val delay = if (android.os.Build.VERSION.SDK_INT >= 30 && format.containsKey(MediaFormat.KEY_ENCODER_DELAY)) {
                format.getInteger(MediaFormat.KEY_ENCODER_DELAY)
            } else {
                1024
            }
            handler?.post {
                if (csd.isNotEmpty()) audioCsd = csd
                audioDelay = delay.coerceAtLeast(0)
                audioReady = true
                maybeOpenFile()
            }
        }
    }

    private fun acceptVideo(bytes: ByteArray, key: Boolean) {
        when (partVideoAdmit(dropKick, awaitSync, key)) {
            PartVideoAdmit.DropKick -> {
                dropKick = false
                requestSyncFrame()
                return
            }
            PartVideoAdmit.WaitForSync -> {
                requestSyncFrame()
                return
            }
            PartVideoAdmit.Write -> awaitSync = false
        }
        val sample = lengthPrefixedSample(bytes)
        val pts = videoOrdinal * frameUs + videoShift
        videoOrdinal += 1
        if (pts > lastVideoPts) lastVideoPts = pts
        lastVideoNs = System.nanoTime()
        val writer = mux
        if (writer == null) earlyVideo.add(Triple(sample, pts, key)) else writer.writeVideo(sample, pts, key)
        flushPendingAudio()
        if (pauseFramePending) {
            pauseFramePending = false
            pauseVideoReady = true
            pauseFrameBytes = sample.size
            if (shiftAfterPauseFrame) {
                shiftAfterPauseFrame = false
                if (overPauseBudget(pendingPauseUs)) {
                    inFilePause = false
                    rememberAndRoll(pendingPauseUs)
                } else {
                    applyPauseShift(pendingPauseUs)
                    inFilePause = false
                }
            }
        }
    }

    private fun acceptAudio(bytes: ByteArray) {
        audioAccepted += 1
        if (pauseSkipAudio > 0) {
            pauseSkipAudio -= 1
        } else if (pauseSilencePending && inFilePause) {
            pauseSilencePending = false
            pauseAudioReady = true
        }
        val pts = audioSamples * 1_000_000L / pcmRate + audioShift
        audioSamples += 1024
        if (videoStalled()) {
            pendingAudio.clear()
            return
        }
        if (pendingAudio.size >= MIC_QUEUE_CAP) return
        pendingAudio.add(bytes to pts)
        flushPendingAudio()
    }

    private fun flushPendingAudio() {
        if (videoStalled()) {
            pendingAudio.clear()
            return
        }
        val limit = if (videoOrdinal <= 0L) return else lastVideoPts + frameUs
        while (pendingAudio.isNotEmpty() && pendingAudio.first().second <= limit) {
            val sample = pendingAudio.removeFirst()
            writeAudioSample(sample.first, sample.second)
        }
    }

    private fun writeAudioSample(bytes: ByteArray, pts: Long) {
        if (pts > lastAudioPts) lastAudioPts = pts
        val writer = mux
        if (writer == null) earlyAudio.add(bytes to pts) else writer.writeAudio(bytes, pts)
    }

    private fun videoStalled(): Boolean {
        val seen = lastVideoNs
        if (seen == 0L) return false
        return System.nanoTime() - seen > VIDEO_STALL_NS
    }

    private fun applyPauseShift(pauseUs: Long) {
        val gap = (pauseUs - frameUs).coerceAtLeast(0L)
        videoShift += gap
        val audioFrame = 1024L * 1_000_000L / pcmRate
        audioShift += (pauseUs - audioFrame).coerceAtLeast(0L)
    }

    private fun overPauseBudget(gap: Long): Boolean {
        val bytes = pauseFrameBytes
        if (bytes < 0 || gap < 0L) return false
        return !pauseFitsBudget(bytes.toLong(), videoBps, gap)
    }

    /** The measured black frame is past F4, so this part ends and the next one starts. */
    private fun rememberAndRoll(gap: Long) {
        if (encoder.isNotEmpty()) onPaddingEncoder(encoder)
        pauseSplit = false
        gapForNext = gap
        lostForNext = false
        if (!ending) beginEnd(rollAfter = true, finishAfter = false, pauseAfter = false)
    }

    /**
     * An in-file pause stays one black frame and one silent frame for the whole span.
     * Past the F4 budget, the part ends instead and resume opens the next one.
     * Returns true when that end has started.
     */
    private fun coverPauseForSeal(stopping: Boolean): Boolean {
        if (!inFilePause || !pauseVideoReady) return false
        val elapsed = pauseLengthUs().coerceAtLeast(frameUs)
        if (overPauseBudget(elapsed)) {
            if (encoder.isNotEmpty()) onPaddingEncoder(encoder)
            inFilePause = false
            if (!stopping) {
                pauseSplit = true
                gapForNext = elapsed
                lostForNext = false
                if (!ending) beginEnd(rollAfter = false, finishAfter = false, pauseAfter = true)
                return true
            }
            return false
        }
        mux?.stretchOpen(elapsed, if (pauseAudioReady) elapsed else 0L)
        return false
    }

    private fun pauseLengthUs(): Long {
        if (pauseStartNs == 0L) return 0L
        return (System.nanoTime() - pauseStartNs) / 1_000L
    }

    private fun dropQueuedPcm() {
        synchronized(sync) { pcmQueue.clear() }
    }

    private fun restampEarly() {
        val videoPts = restampedVideoPts(earlyVideo.size, frameUs)
        val videos = ArrayDeque<Triple<ByteArray, Long, Boolean>>()
        earlyVideo.forEachIndexed { index, sample ->
            videos.add(Triple(sample.first, videoPts[index], sample.third))
        }
        earlyVideo.clear()
        earlyVideo.addAll(videos)
        videoOrdinal = videos.size.toLong()
        val audioPts = restampedAudioPts(earlyAudio.size, pcmRate)
        val audios = ArrayDeque<Pair<ByteArray, Long>>()
        earlyAudio.forEachIndexed { index, sample ->
            audios.add(sample.first to audioPts[index])
        }
        earlyAudio.clear()
        earlyAudio.addAll(audios)
        audioSamples = audios.size.toLong() * 1024L
    }

    private fun beginNextPart(take: TakeSpec) {
        val next = onNextSpec(take)
        spec = next
        fps = next.fps.coerceAtLeast(1)
        beginEncoders(next)
    }

    private fun feedSilence() {
        val codec = audio ?: return
        val zeros = ShortArray(1024 * pcmChannels.coerceAtLeast(1))
        synchronized(sync) {
            pcmQueue.clear()
            pcmQueue.add(zeros)
        }
        val index = try {
            codec.dequeueInputBuffer(0)
        } catch (_: Exception) {
            -1
        }
        if (index >= 0) feedQueuedPcm(codec, index)
    }

    private fun rememberHeard(pcm: ShortArray) {
        if (!micSearch || pcm.isEmpty()) return
        synchronized(sync) {
            val limit = if (expectedHeard < 0) {
                heard.size
            } else {
                (expectedHeard + Chirp.SAMPLE_RATE + Chirp.markSamples()).coerceAtMost(heard.size)
            }
            if (heardCount >= limit) return
            val room = minOf(pcm.size, limit - heardCount)
            pcm.copyInto(heard, heardCount, 0, room)
            heardCount += room
        }
    }

    private fun feedQueuedPcm(codec: MediaCodec, index: Int) {
        val pcm = synchronized(sync) { if (pcmQueue.isEmpty()) null else pcmQueue.removeFirst() }
        if (pcm != null) rememberHeard(pcm)
        if (pcm == null) {
            if (ending) {
                try {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                } catch (_: Exception) {
                }
            } else {
                handler?.postDelayed({ feedQueuedPcm(codec, index) }, 15)
            }
            return
        }
        val buffer = try {
            codec.getInputBuffer(index)
        } catch (_: Exception) {
            null
        } ?: return
        buffer.clear()
        val bytes = ByteBuffer.allocate(pcm.size * 2)
        bytes.asShortBuffer().put(pcm)
        val data = bytes.array()
        buffer.put(data)
        val pts = audioSamples * 1_000_000L / pcmRate + audioShift
        codec.queueInputBuffer(index, 0, data.size, pts, 0)
        audioFed += 1
    }

    private fun startAudio(take: TakeSpec, digital: Boolean) {
        audioRun = true
        externalPcm = take.usbAudio
        if (!take.usbAudio) chirpSearch = take.chirpInTrack || micFellBack
        micSearch = !digital && chirpSearch && !take.usbAudio
        if (!digital && !take.usbAudio) ensureMic()
        val worker = Thread({
            val frame = ShortArray(1024)
            var index = 0L
            while (audioRun) {
                if (audioHold || videoStalled()) {
                    val mic = audioRecord
                    if (mic != null && pcmTap != null && !externalPcm) {
                        val n = mic.read(frame, 0, frame.size)
                        if (n > 0 && !audioHold) pcmTap?.invoke(frame.copyOf(n), pcmRate, pcmChannels)
                    } else {
                        Thread.sleep(10)
                    }
                    continue
                }
                if (externalPcm) {
                    if (!externalHeard) {
                        val silence = ShortArray(1024 * pcmChannels.coerceAtLeast(1))
                        synchronized(sync) {
                            if (pcmQueue.isEmpty() && keepMicFrame(pcmQueue.size)) pcmQueue.add(silence)
                        }
                    }
                    Thread.sleep(5)
                    continue
                }
                val mic = audioRecord
                if (mic != null) {
                    val n = mic.read(frame, 0, frame.size)
                    if (n <= 0) continue
                    if (!audioHold) pcmTap?.invoke(frame.copyOf(n), pcmRate, pcmChannels)
                } else {
                    val offset = markOffsetMs
                    for (i in frame.indices) frame[i] = Chirp.sampleAt(index + i, offset)
                }
                index += frame.size
                synchronized(sync) {
                    if (!audioHold && keepMicFrame(pcmQueue.size)) pcmQueue.add(frame.copyOf())
                }
            }
        }, "CameraCastAudio")
        audioThread = worker
        worker.start()
    }

    private fun ensureMic() {
        if (audioRecord != null) return
        val deviceId = spec?.movieDeviceId ?: 0
        val opened = openMonoRecord(context, deviceId)
        if (opened != null) {
            audioRecord = opened
            return
        }
        if (deviceId != 0) {
            val builtin = openMonoRecord(context, 0)
            if (builtin != null) {
                audioRecord = builtin
                chirpSearch = true
                micSearch = true
                micFellBack = true
                onMicEvent(MicEvent.Fallback)
            }
        }
    }

    private fun ensureExtras(take: TakeSpec) {
        if (extraRecorder != null || take.extraMics.isEmpty()) return
        val recorder = ExtraMicRecorder(
            context,
            take.extraMics,
            take.base,
            take.stamp,
            onSkip = { label -> onMicEvent(MicEvent.Skipped(label)) },
            onEnd = { label -> onMicEvent(MicEvent.Ended(label)) },
        )
        extraRecorder = recorder
        recorder.start()
    }

    private fun releaseMic() {
        val record = audioRecord
        audioRecord = null
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        try {
            record?.release()
        } catch (_: Exception) {
        }
    }

    private fun beginEnd(rollAfter: Boolean, finishAfter: Boolean, pauseAfter: Boolean) {
        if (ending) return
        ending = true
        rolling = rollAfter
        finishing = finishAfter
        closedPart = false
        try {
            video?.signalEndOfInputStream()
        } catch (_: Exception) {
        }
        handler?.postDelayed({ closeCurrent(pauseAfter) }, 700)
    }

    private var videoEos = false
    private var audioEos = false

    private fun noteEos(video: Boolean) {
        if (video) videoEos = true else audioEos = true
        if (ending && videoEos && audioEos) closeCurrent(pauseSplit)
    }

    private fun closeCurrent(pauseAfter: Boolean) {
        if (closedPart) return
        closedPart = true
        val take = spec
        val record = current
        val mediaEnd = mux?.mediaEndUs() ?: lastVideoPts
        val durationUs = partDurationUs(mediaEnd, frameUs)
        if (record != null) {
            record.durationUs = durationUs
            nextStartUs += record.durationUs
            records.add(record)
        }
        current = null
        try {
            mux?.finish()
            movie?.force()
            movie?.let { publishMovie(context, it, durationUs / 1000L) }
        } catch (_: Exception) {
        }
        published = true
        movie?.close()
        movie = null
        mux = null
        muxLive = false
        releaseCodecs()
        videoEos = false
        audioEos = false
        ending = false
        if (rolling && take != null) {
            rolling = false
            pendingAudio.clear()
            dropKick = true
            awaitSync = true
            try {
                beginNextPart(take)
            } catch (_: Exception) {
            }
        } else if (finishing && take != null) {
            writeSidecars(take)
            stopAudio()
            val done = doneCallback
            doneCallback = null
            done?.invoke(records.isNotEmpty())
            thread?.quitSafely()
        } else if (pauseAfter) {
            partClosedForPause = true
            if (resumePending && take != null) {
                resumePending = false
                partClosedForPause = false
                beginNextPart(take)
            }
        } else {
            stopAudio()
        }
    }

    private fun writeSidecars(take: TakeSpec) {
        if (records.isEmpty()) return
        val first = records[0]
        val (heardCopy, heardN, expected) = synchronized(sync) {
            Triple(heard.copyOf(heardCount), heardCount, expectedHeard)
        }
        val recorded = take.mic || take.usbAudio
        val found = if (chirpSearch && take.mic && !take.usbAudio && heardN > 0 && expected >= 0) {
            Chirp.findChirpStart(heardCopy, expected)
        } else {
            null
        }
        val (sample, estimated) = if (chirpSearch && !take.usbAudio) {
            syncPlacement(take.mic, found, expected, markOffsetMs)
        } else if (recorded) {
            syncPlacement(true, null, expected, markOffsetMs)
        } else {
            syncPlacement(false, null, expected, markOffsetMs)
        }
        first.markers.add(
            OtioMarker(
                sample * fps / Chirp.SAMPLE_RATE,
                syncMarkerName(if (chirpSearch) take.mic else recorded, estimated),
            ),
        )
        val parts = records.map {
            OtioPart(it.fileName, it.durationUs, it.startOfDayUs, it.gapBeforeUs, it.lost, it.lostReason, it.markers, it.frameRate)
        }
        val temperatures = finishTemperatures(keep = true)
        val mics = finishExtras()
        val otio = buildOtio(
            sidecarStem(take.base, take.stamp),
            parts,
            syncWavFileName(take.base, take.stamp),
            sample * 1_000_000L / Chirp.SAMPLE_RATE,
            android.os.Build.VERSION.SDK_INT >= 29,
            take.startOfDayUs,
            temperatures,
            mics,
        )
        val chirp = Chirp.markPcm()
        val lead = Chirp.SAMPLE_RATE.toLong()
        val markSamples = sample
        val daySamples = take.startOfDayUs * Chirp.SAMPLE_RATE / 1_000_000L
        val reference = (daySamples + markSamples - lead).coerceAtLeast(0L)
        val zone = TimeZone.getDefault()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(take.wallMs))
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = zone }.format(Date(take.wallMs))
        val wav = syncWav(chirp, Chirp.SAMPLE_RATE, reference, date, time)
        writeTakeSidecars(context, otioFileName(take.base, take.stamp), otio, syncWavFileName(take.base, take.stamp), wav)
    }

    private fun releaseCodecs() {
        videoReady = false
        audioReady = false
        audioFed = 0
        audioAccepted = 0
        pauseSkipAudio = 0
        fan?.detachEncoder()
        try {
            video?.stop()
        } catch (_: Exception) {
        }
        try {
            video?.release()
        } catch (_: Exception) {
        }
        video = null
        try {
            audio?.stop()
        } catch (_: Exception) {
        }
        try {
            audio?.release()
        } catch (_: Exception) {
        }
        audio = null
    }

    private fun finishExtras(): List<OtioMicFile> {
        if (extraFiles.isNotEmpty()) return extraFiles
        val done = extraRecorder?.finish() ?: emptyList()
        extraRecorder = null
        extraFiles = done
        return done
    }

    private fun stopAudio() {
        audioRun = false
        extraRecorder?.discard()
        extraRecorder = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    private fun copyBuffer(buffer: ByteBuffer?, info: MediaCodec.BufferInfo): ByteArray {
        if (buffer == null || info.size <= 0) return ByteArray(0)
        val out = ByteArray(info.size)
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        buffer.get(out)
        return out
    }

    private fun copy(buffer: ByteBuffer?): ByteArray {
        if (buffer == null) return ByteArray(0)
        val dup = buffer.duplicate()
        val out = ByteArray(dup.remaining())
        dup.get(out)
        return out
    }

    private fun requestSyncFrame() {
        val codec = video ?: return
        try {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            codec.setParameters(params)
        } catch (_: Exception) {
        }
    }

    private fun rateMode(mode: String): Int = when (mode) {
        "cbr" -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
        "cq" -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ
        else -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
    }

    private fun syncTemperature(take: TakeSpec) {
        val want = take.saveTemperatures && take.temperatureWidth > 1 && take.temperatureHeight > 1
        val same = want && tempOpen && tempSink != null &&
            tempWidth == take.temperatureWidth && tempHeight == take.temperatureHeight
        if (same) {
            temperatureAccept = !tempPausing
            return
        }
        if (tempOpen || tempSink != null) closeTemperatureFile(keep = true)
        tempWidth = take.temperatureWidth
        tempHeight = take.temperatureHeight
        if (want) openTemperatureFile(take)
    }

    private fun openTemperatureFile(take: TakeSpec) {
        if (tempSink != null) return
        tempSerial += 1
        val name = temperatureFileName(take.base, take.stamp, tempSerial)
        val sink = openTemperatureSink(context, name) ?: return
        tempName = name
        tempSink = sink
        tempOpen = true
        tempFrameCount = 0L
        tempSpanLive = false
        tempCursorUs = timelineUs()
        tempPendingGapUs = 0L
        tempGen += 1
        temperatureAccept = !tempPausing
    }

    private fun closeTemperatureFile(keep: Boolean) {
        temperatureAccept = false
        tempGen += 1
        closeTempSpan()
        val frames = tempFrameCount
        val name = tempName
        for (span in tempSpans) {
            if (span.fileName == name) span.available = frames
        }
        val sink = tempSink
        tempSink = null
        tempOpen = false
        tempFrameCount = 0L
        try {
            sink?.close(keep && frames > 0L)
        } catch (_: Exception) {
        }
        if (frames <= 0L) tempSpans.removeAll { it.fileName == name }
    }

    private fun finishTemperatures(keep: Boolean): List<OtioTemperature> {
        if (tempOpen || tempSink != null) closeTemperatureFile(keep)
        if (!keep) {
            tempSpans.clear()
            tempCursorUs = 0L
            tempPendingGapUs = 0L
            return emptyList()
        }
        return tempSpans.map {
            OtioTemperature(it.fileName, it.sourceStart, it.frames, it.available, it.startUs, it.frameRate)
        }
    }

    private fun holdTemperatures() {
        tempPausing = true
        temperatureAccept = false
        tempGen += 1
        closeTempSpan()
    }

    private fun resumeTemperatures(pauseUs: Long) {
        tempPausing = false
        if (tempOpen) {
            tempPendingGapUs += pauseUs.coerceAtLeast(0L)
            temperatureAccept = true
        }
    }

    private fun writeTemperature(samples: ShortArray) {
        val sink = tempSink ?: return
        if (!temperatureAccept || tempPausing) return
        val width = tempWidth
        val height = tempHeight
        if (width < 1 || height < 1 || samples.size != width * height) return
        if (!tempSpanLive) {
            tempSpanStartFrame = tempFrameCount
            tempSpanStartUs = tempCursorUs + tempPendingGapUs
            tempPendingGapUs = 0L
            tempSpanRate = (spec?.fps ?: 25).coerceAtLeast(1)
            tempSpanLive = true
        }
        try {
            sink.write(samples)
        } catch (_: Exception) {
            return
        }
        tempFrameCount += 1
    }

    private fun closeTempSpan() {
        if (!tempSpanLive) return
        val frames = tempFrameCount - tempSpanStartFrame
        tempSpanLive = false
        if (frames <= 0L) return
        tempSpans.add(
            TempSpan(tempName, tempSpanStartFrame, frames, tempSpanStartUs, tempSpanRate, 0L),
        )
        val spanUs = frames * 1_000_000L / tempSpanRate.coerceAtLeast(1)
        tempCursorUs = tempSpanStartUs + spanUs
    }

    private fun timelineUs(): Long {
        var us = 0L
        for (part in records) us += part.gapBeforeUs + part.durationUs
        val open = current
        if (open != null) us += open.gapBeforeUs
        us += lastVideoPts.coerceAtLeast(0L)
        return us
    }

    private class TempSpan(
        val fileName: String,
        val sourceStart: Long,
        val frames: Long,
        val startUs: Long,
        val frameRate: Int,
        var available: Long,
    )

    private class PartRecord(
        val fileName: String,
        val uri: String?,
        var startOfDayUs: Long,
        var gapBeforeUs: Long,
        var lost: Boolean,
        var lostReason: String?,
        val markers: MutableList<OtioMarker>,
        val frameRate: Int,
        var durationUs: Long = 0L,
    )
}

/** Kick is dropped. The first sample written is a sync sample. */
internal enum class PartVideoAdmit { DropKick, WaitForSync, Write }

internal fun partVideoAdmit(dropKick: Boolean, awaitSync: Boolean, key: Boolean): PartVideoAdmit {
    if (dropKick) return PartVideoAdmit.DropKick
    if (awaitSync && !key) return PartVideoAdmit.WaitForSync
    return PartVideoAdmit.Write
}

/** Last sample PTS plus its duration, including a stretched pause. At least one frame. */
internal fun partDurationUs(mediaEndUs: Long, frameUs: Long): Long = maxOf(mediaEndUs, frameUs)

/** The microphone queue never grows past this, including across a part switch. */
internal const val MIC_QUEUE_CAP = 64

internal fun keepMicFrame(queueSize: Int, cap: Int = MIC_QUEUE_CAP): Boolean = queueSize < cap

private const val VIDEO_STALL_NS = 500_000_000L
