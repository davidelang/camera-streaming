package com.davidlang.cameracast

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class TakeSegment(val file: File, val gapBeforeUs: Long)

data class JoinOutcome(val ok: Boolean, val micRecorded: Boolean, val digitalMark: Boolean)

private fun logJoin(error: Exception) {
    android.util.Log.e("CameraCast", "joinTakes ${error.message}")
}

/**
 * Concatenate finalized camera segments. A pause or a lens break is one black keyframe
 * held for [TakeSegment.gapBeforeUs], plus one silent audio frame when the microphone
 * was recorded. A pause that ends the take is [trailingGapUs] after the last segment.
 * When the microphone was not recorded, the file gains one audio track: silence, with
 * the sync chirp at [markOffsetMs]. That path does not mix a second copy into a microphone track.
 */
fun joinTakes(
    segments: List<TakeSegment>,
    trailingGapUs: Long,
    output: File,
    markOffsetMs: Long,
): JoinOutcome {
    val failed = JoinOutcome(false, false, false)
    val files = segments.filter { it.file.exists() && it.file.length() > 0L }
    if (files.isEmpty()) return failed
    val probe = try {
        open(files[0].file)
    } catch (e: Exception) {
        logJoin(e)
        return failed
    }
    val micRecorded = probe.audio != null
    if (micRecorded && files.size == 1 && files[0].gapBeforeUs <= 0L && trailingGapUs <= 0L) {
        try {
            probe.extractor.release()
        } catch (_: Exception) {
        }
        return try {
            files[0].file.copyTo(output, overwrite = true)
            JoinOutcome(output.length() > 0L, true, false)
        } catch (e: Exception) {
            logJoin(e)
            if (output.exists()) output.delete()
            failed
        }
    }
    var muxer: MediaMuxer? = null
    var digital: DigitalAudio? = null
    val extractors = arrayListOf(probe.extractor)
    return try {
        val first = probe
        val video = first.video ?: return failed
        val inject = !micRecorded
        val encoder = if (inject) DigitalAudio(Chirp.SAMPLE_RATE, markOffsetMs) else null
        digital = encoder
        if (encoder != null && !encoder.prepare()) return failed
        muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val out = muxer
        val videoFormat = video.format
        intOrNull(videoFormat, MediaFormat.KEY_ROTATION)?.let {
            out.setOrientationHint(it)
        }
        val videoTrack = out.addTrack(videoFormat)
        val audioFormat = when {
            first.audio != null -> first.audio.format
            encoder != null -> encoder.outputFormat()
            else -> null
        }
        val audioTrack = if (audioFormat != null) out.addTrack(audioFormat) else -1
        out.start()
        val black = encodeBlack(videoFormat)
        val silence = if (!inject && audioTrack >= 0 && first.audio != null) {
            encodeSilence(first.audio.format)
        } else {
            null
        }
        val holdAudio = if (inject) -1 else audioTrack
        var timeline = 0L
        var lastVideo = 0L
        for (segment in files) {
            if (segment.gapBeforeUs > 0L) {
                val stamps = PauseSpan.blankTimestamps(timeline, segment.gapBeforeUs)
                writeHold(out, videoTrack, holdAudio, black, silence, stamps.blankPts, bufferSize(videoFormat))
                timeline = stamps.nextLivePts
            }
            val opened = if (segment === files[0]) first else open(segment.file)
            val copied = copyTrack(opened.video, out, videoTrack, timeline)
            val copiedAudio = if (!inject && audioTrack >= 0) copyTrack(opened.audio, out, audioTrack, timeline) else 0L
            val end = maxOf(copied, copiedAudio)
            if (end > timeline) timeline = end
            lastVideo = timeline
            if (segment !== files[0]) {
                opened.extractor.release()
            }
        }
        var audioEnd = timeline
        if (trailingGapUs > 0L) {
            val stamps = PauseSpan.blankTimestamps(lastVideo, trailingGapUs)
            writeHold(out, videoTrack, holdAudio, black, silence, stamps.blankPts, bufferSize(videoFormat))
            writeHold(out, videoTrack, holdAudio, black, silence, stamps.nextLivePts, bufferSize(videoFormat))
            audioEnd = stamps.nextLivePts
        }
        if (inject) {
            if (encoder == null || audioTrack < 0 || !encoder.write(out, audioTrack, audioEnd)) return failed
        }
        out.stop()
        val mixed = encoder?.placedIn(audioEnd) == true
        JoinOutcome(output.length() > 0L, micRecorded, mixed)
    } catch (e: Exception) {
        logJoin(e)
        failed
    } finally {
        try {
            digital?.release()
        } catch (_: Exception) {
        }
        try {
            muxer?.release()
        } catch (_: Exception) {
        }
        extractors.forEach {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        if (output.length() <= 0L) output.delete()
    }
}

private class Opened(val extractor: MediaExtractor, val video: Track?, val audio: Track?)

private class Track(val extractor: MediaExtractor, val index: Int, val format: MediaFormat)

private fun open(file: File): Opened {
    val extractor = MediaExtractor()
    extractor.setDataSource(file.absolutePath)
    var video: Track? = null
    var audio: Track? = null
    for (i in 0 until extractor.trackCount) {
        val format = extractor.getTrackFormat(i)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
        if (video == null && mime.startsWith("video/")) video = Track(extractor, i, format)
        else if (audio == null && mime.startsWith("audio/")) audio = Track(extractor, i, format)
    }
    return Opened(extractor, video, audio)
}

private fun copyTrack(track: Track?, muxer: MediaMuxer, outTrack: Int, timelineUs: Long): Long {
    if (track == null || outTrack < 0) return timelineUs
    track.extractor.selectTrack(track.index)
    track.extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
    val max = bufferSize(track.format)
    val buffer = ByteBuffer.allocateDirect(max)
    val info = MediaCodec.BufferInfo()
    var first = -1L
    var last = timelineUs
    while (true) {
        buffer.clear()
        val size = track.extractor.readSampleData(buffer, 0)
        if (size < 0) break
        if (track.extractor.sampleTrackIndex == track.index) {
            val pts = track.extractor.sampleTime
            if (first < 0L) first = pts
            info.offset = 0
            info.size = size
            info.flags = track.extractor.sampleFlags
            info.presentationTimeUs = timelineUs + (pts - first).coerceAtLeast(0L)
            muxer.writeSampleData(outTrack, buffer, info)
            last = info.presentationTimeUs
        }
        track.extractor.advance()
    }
    track.extractor.unselectTrack(track.index)
    return last
}

private fun writeHold(
    muxer: MediaMuxer,
    videoTrack: Int,
    audioTrack: Int,
    black: ByteArray?,
    silence: ByteArray?,
    pts: Long,
    capacity: Int,
) {
    if (black != null) {
        val buffer = ByteBuffer.allocateDirect(maxOf(capacity, black.size))
        buffer.put(black)
        buffer.flip()
        val info = MediaCodec.BufferInfo()
        info.offset = 0
        info.size = black.size
        info.presentationTimeUs = pts
        info.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME
        muxer.writeSampleData(videoTrack, buffer, info)
    }
    if (silence != null && audioTrack >= 0) {
        val buffer = ByteBuffer.allocateDirect(silence.size)
        buffer.put(silence)
        buffer.flip()
        val info = MediaCodec.BufferInfo()
        info.offset = 0
        info.size = silence.size
        info.presentationTimeUs = pts
        info.flags = 0
        muxer.writeSampleData(audioTrack, buffer, info)
    }
}

private fun bufferSize(format: MediaFormat): Int {
    val known = intOrNull(format, MediaFormat.KEY_MAX_INPUT_SIZE)
    if (known != null && known > 0) return known
    val w = intOrNull(format, MediaFormat.KEY_WIDTH) ?: 1920
    val h = intOrNull(format, MediaFormat.KEY_HEIGHT) ?: 1080
    return (w * h).coerceAtLeast(256 * 1024)
}

private fun encodeBlack(source: MediaFormat): ByteArray? {
    val mime = source.getString(MediaFormat.KEY_MIME) ?: return null
    val width = intOrNull(source, MediaFormat.KEY_WIDTH) ?: return null
    val height = intOrNull(source, MediaFormat.KEY_HEIGHT) ?: return null
    val bitrate = intOrNull(source, MediaFormat.KEY_BIT_RATE) ?: (width * height * 4).coerceIn(2_000_000, 40_000_000)
    val frameRate = intOrNull(source, MediaFormat.KEY_FRAME_RATE) ?: 30
    val profile = intOrNull(source, MediaFormat.KEY_PROFILE)
    val level = intOrNull(source, MediaFormat.KEY_LEVEL)
    val withProfile = encodeBlackOnce(mime, width, height, bitrate, frameRate, profile, level)
    if (withProfile != null) return withProfile
    return encodeBlackOnce(mime, width, height, bitrate, frameRate, null, null)
}

private fun encodeBlackOnce(
    mime: String,
    width: Int,
    height: Int,
    bitrate: Int,
    frameRate: Int,
    profile: Int?,
    level: Int?,
): ByteArray? {
    val codec = try {
        MediaCodec.createEncoderByType(mime)
    } catch (_: Exception) {
        return null
    }
    try {
        val caps = codec.codecInfo.getCapabilitiesForType(mime)
        val semi = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        val planar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
        val color = when {
            caps.colorFormats.contains(semi) -> semi
            caps.colorFormats.contains(planar) -> planar
            else -> return null
        }
        val format = MediaFormat.createVideoFormat(mime, width, height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, color)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        if (profile != null) format.setInteger(MediaFormat.KEY_PROFILE, profile)
        if (level != null) format.setInteger(MediaFormat.KEY_LEVEL, level)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val yuv = blackYuv(width, height, color == semi)
        val inIndex = codec.dequeueInputBuffer(500_000)
        if (inIndex < 0) return null
        val input = codec.getInputBuffer(inIndex) ?: return null
        input.clear()
        if (input.remaining() < yuv.size) return null
        input.put(yuv)
        codec.queueInputBuffer(inIndex, 0, yuv.size, 0, 0)
        val eos = codec.dequeueInputBuffer(500_000)
        if (eos >= 0) codec.queueInputBuffer(eos, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + 1500
        var key: ByteArray? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val out = codec.dequeueOutputBuffer(info, 10_000)
            if (out == MediaCodec.INFO_TRY_AGAIN_LATER) continue
            if (out < 0) continue
            val data = codec.getOutputBuffer(out)
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (data != null && info.size > 0 && !isConfig && key == null) {
                val bytes = ByteArray(info.size)
                data.position(info.offset)
                data.limit(info.offset + info.size)
                data.get(bytes)
                key = bytes
            }
            codec.releaseOutputBuffer(out, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        return key
    } catch (_: Exception) {
        return null
    } finally {
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        codec.release()
    }
}

private fun blackYuv(width: Int, height: Int, semiPlanar: Boolean): ByteArray {
    val ySize = width * height
    val cSize = ySize / 4
    val out = ByteArray(ySize + cSize * 2)
    if (semiPlanar) {
        for (i in ySize until out.size) out[i] = 128.toByte()
    } else {
        for (i in ySize until out.size) out[i] = 128.toByte()
    }
    return out
}

private fun encodeSilence(source: MediaFormat): ByteArray? {
    val mime = source.getString(MediaFormat.KEY_MIME) ?: return null
    val rate = intOrNull(source, MediaFormat.KEY_SAMPLE_RATE) ?: 44100
    val channels = intOrNull(source, MediaFormat.KEY_CHANNEL_COUNT) ?: 1
    val bitrate = intOrNull(source, MediaFormat.KEY_BIT_RATE) ?: 64_000
    val codec = try {
        MediaCodec.createEncoderByType(mime)
    } catch (_: Exception) {
        return null
    }
    try {
        val format = MediaFormat.createAudioFormat(mime, rate, channels)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val samples = 1024 * channels
        val pcm = ByteArray(samples * 2)
        val inIndex = codec.dequeueInputBuffer(500_000)
        if (inIndex < 0) return null
        val input = codec.getInputBuffer(inIndex) ?: return null
        input.clear()
        input.put(pcm)
        codec.queueInputBuffer(inIndex, 0, pcm.size, 0, 0)
        val eos = codec.dequeueInputBuffer(500_000)
        if (eos >= 0) codec.queueInputBuffer(eos, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + 1500
        var frame: ByteArray? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val out = codec.dequeueOutputBuffer(info, 10_000)
            if (out == MediaCodec.INFO_TRY_AGAIN_LATER) continue
            if (out < 0) continue
            val data = codec.getOutputBuffer(out)
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (data != null && info.size > 0 && !isConfig && frame == null) {
                val bytes = ByteArray(info.size)
                data.position(info.offset)
                data.limit(info.offset + info.size)
                data.get(bytes)
                frame = bytes
            }
            codec.releaseOutputBuffer(out, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        return frame
    } catch (_: Exception) {
        return null
    } finally {
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        codec.release()
    }
}

private fun intOrNull(format: MediaFormat, key: String): Int? = try {
    format.getInteger(key)
} catch (_: Exception) {
    null
}

/**
 * One AAC track of silence with the chirp PCM at [offsetMs].
 * Frames queued while the encoder reports its output format are kept and written later.
 */
private class DigitalAudio(private val sampleRate: Int, private val offsetMs: Long) {
    private val frameSamples = 1024
    private var codec: MediaCodec? = null
    private var trackFormat: MediaFormat? = null
    private val staged = ArrayList<StagedSample>()
    private var sentSamples = 0L
    private var inputDone = false
    private var outputDone = false
    private var failed = false

    fun prepare(): Boolean {
        val created = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        } catch (e: Exception) {
            logJoin(e)
            return false
        }
        codec = created
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1)
            format.setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frameSamples * 2)
            created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            created.start()
        } catch (e: Exception) {
            logJoin(e)
            return false
        }
        val deadline = SystemClock.elapsedRealtime() + 2_000
        var spins = 0
        while (trackFormat == null && !failed && spins < 40 && SystemClock.elapsedRealtime() < deadline) {
            step(Long.MAX_VALUE / 4, null, -1)
            spins++
        }
        return trackFormat != null && !failed
    }

    fun outputFormat(): MediaFormat? = trackFormat

    fun placedIn(durationUs: Long): Boolean {
        val start = if (offsetMs <= 0L) 0L else offsetMs * sampleRate / 1000L
        return start < totalSamples(durationUs)
    }

    fun write(muxer: MediaMuxer, track: Int, durationUs: Long): Boolean {
        for (sample in staged) writeSample(muxer, track, sample)
        staged.clear()
        val total = totalSamples(durationUs)
        val seconds = (total / sampleRate).coerceAtLeast(1L)
        val deadline = SystemClock.elapsedRealtime() + 20_000L + seconds * 200L
        while (!outputDone && !failed && SystemClock.elapsedRealtime() < deadline) {
            step(total, muxer, track)
        }
        return outputDone && !failed
    }

    fun release() {
        val current = codec ?: return
        codec = null
        try {
            current.stop()
        } catch (_: Exception) {
        }
        current.release()
    }

    private fun totalSamples(durationUs: Long): Long {
        return ((durationUs.coerceAtLeast(0L) * sampleRate) / 1_000_000L).coerceAtLeast(1L)
    }

    private fun step(totalSamples: Long, muxer: MediaMuxer?, track: Int) {
        val current = codec ?: return
        if (failed) return
        if (!inputDone) {
            val inIndex = try {
                current.dequeueInputBuffer(10_000)
            } catch (e: Exception) {
                logJoin(e)
                failed = true
                return
            }
            if (inIndex >= 0) {
                val input = current.getInputBuffer(inIndex)
                if (input == null || input.capacity() < frameSamples * 2) {
                    failed = true
                    return
                }
                if (sentSamples >= totalSamples) {
                    try {
                        current.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } catch (e: Exception) {
                        logJoin(e)
                        failed = true
                        return
                    }
                    inputDone = true
                } else {
                    input.clear()
                    input.order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until frameSamples) {
                        val index = sentSamples + i
                        val sample = if (index >= totalSamples) 0 else Chirp.sampleAt(index, offsetMs)
                        input.putShort(sample)
                    }
                    val pts = sentSamples * 1_000_000L / sampleRate
                    try {
                        current.queueInputBuffer(inIndex, 0, frameSamples * 2, pts, 0)
                    } catch (e: Exception) {
                        logJoin(e)
                        failed = true
                        return
                    }
                    sentSamples += frameSamples
                }
            }
        }
        val info = MediaCodec.BufferInfo()
        val out = try {
            current.dequeueOutputBuffer(info, 10_000)
        } catch (e: Exception) {
            logJoin(e)
            failed = true
            return
        }
        if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            trackFormat = current.outputFormat
            return
        }
        if (out < 0) return
        val data = current.getOutputBuffer(out)
        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        if (data != null && info.size > 0 && !config) {
            val bytes = ByteArray(info.size)
            data.position(info.offset)
            data.limit(info.offset + info.size)
            data.get(bytes)
            val flags = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG.inv() and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
            val sample = StagedSample(bytes, info.presentationTimeUs, flags)
            if (muxer == null || track < 0) staged.add(sample) else writeSample(muxer, track, sample)
        }
        current.releaseOutputBuffer(out, false)
        if (eos) outputDone = true
    }

    private fun writeSample(muxer: MediaMuxer, track: Int, sample: StagedSample) {
        val buffer = ByteBuffer.allocateDirect(sample.data.size)
        buffer.put(sample.data)
        buffer.flip()
        val info = MediaCodec.BufferInfo()
        info.set(0, sample.data.size, sample.ptsUs, sample.flags)
        muxer.writeSampleData(track, buffer, info)
    }
}

private class StagedSample(val data: ByteArray, val ptsUs: Long, val flags: Int)
