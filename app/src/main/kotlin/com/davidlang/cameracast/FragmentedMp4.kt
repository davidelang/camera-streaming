package com.davidlang.cameracast

/**
 * Fragmented MP4 with the moov at the front. A kill keeps every finished fragment.
 * The caller fsyncs about every 10 seconds. Timecode, the encoder-delay edit list,
 * the encoding-tool tag, and the optional location are standard boxes.
 */
class FragmentedMp4(private val out: Mp4Out) {
    private var width = 0
    private var height = 0
    private var frameRate = 30
    private var rotation = 0
    private var codec = "h264"
    private var videoCsd = ByteArray(0)
    private var audioCsd = ByteArray(0)
    private var audioDelay = 1024
    private var sampleRate = 48_000
    private var tool = "avc"
    private var location: Pair<Double, Double>? = null
    private var firstFrameUs = 0L
    private var createdUnix = 0L
    private var started = false
    private var sequence = 1
    private var videoBaseUs = 0L
    private var audioBaseUs = 0L
    private var sawVideo = false
    private var sawAudio = false
    private var timecodeWritten = false
    private val lock = Any()
    private var elstAt = -1L
    private var videoTailAt = -1L
    private var audioTailAt = -1L
    private var videoTailPts = 0L
    private var audioTailPts = 0L
    private var fragmentOpenedUs = 0L
    private var lastWrittenVideoUs = 0L
    private var lastWrittenAudioUs = 0L
    private var timecodeDurAt = -1L
    private val headerDurations = ArrayList<HeaderDuration>()
    private val video = ArrayList<Sample>()
    private val audio = ArrayList<Sample>()
    private var lastVideo: Sample? = null
    private var lastAudio: Sample? = null

    fun configure(
        width: Int,
        height: Int,
        frameRate: Int,
        rotationDegrees: Int,
        codec: String,
        videoCsd: ByteArray,
        audioCsd: ByteArray,
        audioDelaySamples: Int,
        sampleRate: Int,
        tool: String,
        location: Pair<Double, Double>?,
        firstFrameTimeUs: Long,
        creationUnixMs: Long,
    ) {
        this.width = width.coerceAtLeast(2)
        this.height = height.coerceAtLeast(2)
        this.frameRate = frameRate.coerceAtLeast(1)
        this.rotation = ((rotationDegrees % 360) + 360) % 360
        this.codec = codec
        this.videoCsd = videoCsd
        this.audioCsd = if (audioCsd.isNotEmpty()) audioCsd else aacAudioSpecificConfig(sampleRate, 1)
        this.audioDelay = audioDelaySamples.coerceAtLeast(0)
        this.sampleRate = sampleRate.coerceAtLeast(1)
        this.tool = tool.replace("Camera Cast", codecLabel(codec)).replace("cameracast", codecLabel(codec))
        this.location = location
        this.firstFrameUs = firstFrameTimeUs.coerceAtLeast(0L)
        this.createdUnix = creationUnixMs
    }

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            val moov = moov()
            val local = elstDurationOffset(moov)
            out.write(ftyp())
            val at = out.position()
            out.write(moov)
            elstAt = if (local >= 0) at + local else -1
            noteHeaderDurations(moov, at)
        }
    }

    fun writeVideo(sample: ByteArray, ptsUs: Long, key: Boolean) {
        if (sample.isEmpty()) return
        val flags = if (key) 0x02000000 else 0x01010000
        synchronized(lock) {
            if (!started) return
            queue(video, true, sample, ptsUs, flags)
        }
    }

    fun writeAudio(sample: ByteArray, ptsUs: Long) {
        if (sample.isEmpty()) return
        synchronized(lock) {
            if (!started) return
            val end = videoEndUs()
            if (sawVideo && ptsUs > end + frameUs()) return
            queue(audio, false, sample, ptsUs, 0x02000000)
        }
    }

    /**
     * The open pause sample, or the one already sealed, covers [videoUs] and [audioUs].
     * A later checkpoint keeps that length in the edit list.
     */
    fun stretchOpen(videoUs: Long, audioUs: Long) {
        synchronized(lock) {
            if (videoUs > 0L) stretchTrack(video = true, durationUs = videoUs)
            if (audioUs > 0L) stretchTrack(video = false, durationUs = audioUs)
        }
    }

    /** Writes every queued sample, including the latest, so a sync can keep it. */
    fun checkpoint() {
        synchronized(lock) {
            trimAudioOpen()
            closeOpen(video, true)
            closeOpen(audio, false)
            flush()
            patchEdit()
            patchTimecode()
            patchDurations()
        }
    }

    fun finish() {
        synchronized(lock) {
            trimAudioOpen()
            closeOpen(video, true)
            closeOpen(audio, false)
            flush()
            patchEdit()
            patchTimecode()
            patchDurations()
        }
    }

    fun bytesWritten(): Long = out.position()

    /** PTS plus duration of the picture, after stretchOpen. Audio does not extend it. */
    fun mediaEndUs(): Long = synchronized(lock) { videoEndUs() }

    private fun queue(list: ArrayList<Sample>, videoTrack: Boolean, data: ByteArray, ptsUs: Long, flags: Int) {
        val pts = ptsUs.coerceAtLeast(0L)
        val previous = if (videoTrack) lastVideo else lastAudio
        if (previous != null) {
            val duration = (pts - previous.ptsUs).coerceAtLeast(1L)
            list.add(previous.copy(durationUs = duration))
        }
        val next = Sample(data, pts, flags, frameUs())
        if (videoTrack) lastVideo = next else lastAudio = next
        if (!sawVideo && videoTrack) sawVideo = true
        if (!sawAudio && !videoTrack) sawAudio = true
        if (fragmentOpenedUs == 0L) fragmentOpenedUs = pts
        if (pts - fragmentOpenedUs >= 1_000_000L) {
            flush()
            fragmentOpenedUs = pts
        }
    }

    private fun closeOpen(list: ArrayList<Sample>, videoTrack: Boolean) {
        val open = if (videoTrack) lastVideo else lastAudio
        if (open == null) return
        list.add(open)
        if (videoTrack) lastVideo = null else lastAudio = null
    }

    private fun flush() {
        if (video.isEmpty() && audio.isEmpty()) return
        val videoEnd = video.lastOrNull()?.let { it.ptsUs + it.durationUs } ?: 0L
        val audioEnd = audio.lastOrNull()?.let { it.ptsUs + it.durationUs } ?: 0L
        if (videoEnd > lastWrittenVideoUs) lastWrittenVideoUs = videoEnd
        if (audioEnd > lastWrittenAudioUs) lastWrittenAudioUs = audioEnd
        writeFragment()
        video.clear()
        audio.clear()
        fragmentOpenedUs = 0L
    }

    private fun writeFragment() {
        val tracks = ArrayList<TrackRun>()
        if (video.isNotEmpty()) {
            val base = video.first().ptsUs
            tracks.add(TrackRun(1, MICRO, base, video.map { it.toPiece(MICRO) }))
        }
        if (audio.isNotEmpty()) {
            val baseUs = audio.first().ptsUs
            val base = usToSamples(baseUs)
            tracks.add(TrackRun(2, sampleRate, base, audio.map { audioPiece(it) }))
        }
        if (!timecodeWritten) {
            val fps = frameRate
            val frameNumber = timecodeFrames(firstFrameUs, fps).toInt()
            val data = be32(frameNumber)
            tracks.add(TrackRun(3, fps, 0L, listOf(Piece(data, 1, 0x02000000))))
            timecodeWritten = true
        }
        if (tracks.isEmpty()) return
        val moofStart = out.position()
        val moof = moof(tracks)
        noteTailOffsets(moofStart, tracks)
        val mdatBody = ByteArray(tracks.sumOf { run -> run.pieces.sumOf { it.data.size } })
        var pos = 0
        for (run in tracks) {
            for (piece in run.pieces) {
                piece.data.copyInto(mdatBody, pos)
                pos += piece.data.size
            }
        }
        out.write(moof)
        out.write(box("mdat", mdatBody))
        sequence++
    }

    private fun stretchTrack(video: Boolean, durationUs: Long) {
        val dur = durationUs.coerceAtLeast(1L)
        val open = if (video) lastVideo else lastAudio
        if (open != null) {
            val stretched = open.copy(durationUs = dur)
            if (video) lastVideo = stretched else lastAudio = stretched
            return
        }
        val at = if (video) videoTailAt else audioTailAt
        if (at < 0L) return
        val units = if (video) dur.coerceAtMost(0x7FFFFFFFL).toInt() else usToSamples(dur).coerceIn(1L, 0x7FFFFFFFL).toInt()
        patchU32(at, units)
        val pts = if (video) videoTailPts else audioTailPts
        val end = pts + dur
        if (video) {
            if (end > lastWrittenVideoUs) lastWrittenVideoUs = end
        } else if (end > lastWrittenAudioUs) {
            lastWrittenAudioUs = end
        }
    }

    private fun noteTailOffsets(moofStart: Long, tracks: List<TrackRun>) {
        var rel = 24
        for (run in tracks) {
            val n = run.pieces.size
            if (n > 0 && run.trackId == 1) {
                videoTailAt = moofStart + rel + 64 + (n - 1) * 12
                videoTailPts = video.lastOrNull()?.ptsUs ?: videoTailPts
            } else if (n > 0 && run.trackId == 2) {
                audioTailAt = moofStart + rel + 64 + (n - 1) * 12
                audioTailPts = audio.lastOrNull()?.ptsUs ?: audioTailPts
            } else if (n > 0 && run.trackId == 3 && timecodeDurAt < 0L) {
                timecodeDurAt = moofStart + rel + 64
            }
            rel += 64 + n * 12
        }
    }

    private fun videoEndUs(): Long {
        val openVideo = lastVideo?.let { it.ptsUs + it.durationUs } ?: 0L
        return maxOf(lastWrittenVideoUs, openVideo)
    }

    private fun sampleEndUs(): Long = videoEndUs()

    /** The open audio sample must not run past the picture. */
    private fun trimAudioOpen() {
        if (!sawVideo) return
        val end = videoEndUs()
        val open = lastAudio ?: return
        if (open.ptsUs >= end) {
            lastAudio = null
            return
        }
        val maxDur = (end - open.ptsUs).coerceAtLeast(1L)
        if (open.durationUs > maxDur) lastAudio = open.copy(durationUs = maxDur)
    }

    private fun patchEdit() {
        val ms = (sampleEndUs() / 1000L).toInt()
        if (elstAt >= 0 && ms > 0) patchU32(elstAt, ms)
    }

    private fun noteHeaderDurations(moov: ByteArray, base: Long) {
        headerDurations.clear()
        var i = 0
        while (i + 40 < moov.size) {
            val version = moov[i + 4].toInt() and 0xFF
            if (version == 1 && fourccAt(moov, i, "mvhd")) {
                headerDurations.add(HeaderDuration(base + i + 28, readU32(moov, i + 24)))
            } else if (version == 1 && fourccAt(moov, i, "tkhd")) {
                headerDurations.add(HeaderDuration(base + i + 32, 1000))
            } else if (version == 1 && fourccAt(moov, i, "mdhd")) {
                headerDurations.add(HeaderDuration(base + i + 28, readU32(moov, i + 24)))
            }
            i++
        }
    }

    /** Movie timescale for mvhd and tkhd. Each mdhd uses its own timescale. */
    private fun patchDurations() {
        val us = sampleEndUs()
        if (us <= 0L) return
        for (field in headerDurations) {
            val scale = field.timescale.coerceAtLeast(1)
            val units = if (scale == MICRO) us else us * scale.toLong() / MICRO
            patchU64(field.at, units.coerceAtLeast(0L))
        }
    }

    private fun patchTimecode() {
        val at = timecodeDurAt
        if (at < 0L) return
        patchU32(at, timecodeSpanFrames())
    }

    private fun timecodeSpanFrames(): Int {
        val end = videoEndUs()
        if (end <= 0L) return 1
        val frames = (end * frameRate + 1_000_000L - 1L) / 1_000_000L
        return frames.coerceIn(1L, 0x7FFFFFFFL).toInt()
    }

    private fun patchU32(at: Long, value: Int) {
        val end = out.position()
        out.seek(at)
        out.write(be32(value))
        out.seek(end)
    }

    private fun patchU64(at: Long, value: Long) {
        val end = out.position()
        out.seek(at)
        val bytes = ByteArray(8)
        var v = value
        for (i in 7 downTo 0) {
            bytes[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
        out.write(bytes)
        out.seek(end)
    }

    private fun audioPiece(sample: Sample): Piece {
        val samples = usToSamples(sample.durationUs).toInt().coerceAtLeast(1)
        return Piece(sample.data, samples, sample.flags)
    }

    private fun usToSamples(us: Long): Long =
        (us.coerceAtLeast(0L) * sampleRate + 500_000L) / 1_000_000L

    private fun frameUs(): Long = 1_000_000L / frameRate

    private fun ftyp(): ByteArray {
        val body = Buf()
        body.fourcc("iso5")
        body.u32(0)
        body.fourcc("iso5")
        body.fourcc("iso6")
        body.fourcc("mp42")
        body.fourcc("isom")
        return box("ftyp", body.bytes())
    }

    private fun moov(): ByteArray {
        val created = version1Seconds(createdUnix)
        val parts = ArrayList<ByteArray>()
        parts.add(mvhd(created))
        parts.add(videoTrak(created))
        parts.add(audioTrak(created))
        parts.add(timeTrak(created))
        parts.add(mvex())
        parts.add(udta())
        return box("moov", concat(parts))
    }

    private fun mvhd(created: Long): ByteArray {
        val b = Buf()
        b.u32(0x01000000)
        b.u64(created)
        b.u64(created)
        b.u32(1000)
        b.u64(0)
        b.u32(0x00010000)
        b.u16(0x0100)
        b.u16(0)
        b.u32(0)
        b.u32(0)
        b.bytes(matrix(0, 0, 0))
        repeat(6) { b.u32(0) }
        b.u32(4)
        return box("mvhd", b.bytes())
    }

    private fun videoTrak(created: Long): ByteArray {
        val configType = when (codec) {
            "hevc" -> "hvcC"
            "av1" -> "av1C"
            else -> "avcC"
        }
        val fourcc = when (codec) {
            "hevc" -> "hvc1"
            "av1" -> "av01"
            else -> "avc1"
        }
        val entry = visualEntry(fourcc, configType, videoCsd)
        val stbl = stbl(entry)
        val minf = minf("vmhd", vmhd(), stbl)
        val mdia = mdia(created, MICRO, "vide", "Video", minf)
        return trak(created, 1, 0, width, height, rotation, mdia)
    }

    private fun audioTrak(created: Long): ByteArray {
        val entry = audioEntry()
        val stbl = stbl(entry)
        val minf = minf("smhd", smhd(), stbl)
        val mdia = mdia(created, sampleRate, "soun", "Sound", minf)
        val edts = edts()
        return trak(created, 2, 0x0100, 0, 0, 0, concat(listOf(edts, mdia)))
    }

    private fun timeTrak(created: Long): ByteArray {
        val entry = tmcdEntry()
        val stbl = stbl(entry)
        val minf = minf("gmhd", gmhd(), stbl)
        val mdia = mdia(created, frameRate, "tmcd", "Timecode", minf)
        return trak(created, 3, 0, 0, 0, 0, mdia)
    }

    private fun trak(created: Long, id: Int, volume: Int, w: Int, h: Int, degrees: Int, body: ByteArray): ByteArray {
        return box("trak", concat(listOf(tkhd(created, id, volume, w, h, degrees), body)))
    }

    private fun tkhd(created: Long, id: Int, volume: Int, w: Int, h: Int, degrees: Int): ByteArray {
        val b = Buf()
        b.u32(0x01000003)
        b.u64(created)
        b.u64(created)
        b.u32(id)
        b.u32(0)
        b.u64(0)
        b.u32(0)
        b.u32(0)
        b.u16(0)
        b.u16(0)
        b.u16(volume)
        b.u16(0)
        b.bytes(matrix(degrees, w, h))
        b.u32(w shl 16)
        b.u32(h shl 16)
        return box("tkhd", b.bytes())
    }

    private fun edts(): ByteArray {
        val b = Buf()
        b.u32(0)
        b.u32(1)
        b.u32(0x7FFFFFFF)
        b.u32(audioDelay)
        b.u32(0x00010000)
        return box("edts", box("elst", b.bytes()))
    }

    private fun elstDurationOffset(moov: ByteArray): Long {
        for (i in 4 until moov.size - 16) {
            if (moov[i] == 'e'.code.toByte() && moov[i + 1] == 'l'.code.toByte() &&
                moov[i + 2] == 's'.code.toByte() && moov[i + 3] == 't'.code.toByte()
            ) {
                return (i + 12).toLong()
            }
        }
        return -1
    }

    private fun mdia(created: Long, timescale: Int, handler: String, name: String, minf: ByteArray): ByteArray {
        return box("mdia", concat(listOf(mdhd(created, timescale), hdlr(handler, name), minf)))
    }

    private fun mdhd(created: Long, timescale: Int): ByteArray {
        val b = Buf()
        b.u32(0x01000000)
        b.u64(created)
        b.u64(created)
        b.u32(timescale)
        b.u64(0)
        b.u16(0x55C4)
        b.u16(0)
        return box("mdhd", b.bytes())
    }

    private fun hdlr(handler: String, name: String): ByteArray {
        val b = Buf()
        b.u32(0)
        b.u32(0)
        b.fourcc(handler)
        b.u32(0)
        b.u32(0)
        b.u32(0)
        b.bytes(name.encodeToByteArray())
        b.u8(0)
        return box("hdlr", b.bytes())
    }

    private fun minf(headerType: String, header: ByteArray, stbl: ByteArray): ByteArray {
        val head = if (headerType == "gmhd") header else box(headerType, header)
        return box("minf", concat(listOf(head, dinf(), stbl)))
    }

    private fun vmhd(): ByteArray {
        val b = Buf()
        b.u32(1)
        b.u16(0)
        b.u16(0)
        b.u16(0)
        b.u16(0)
        return b.bytes()
    }

    private fun smhd(): ByteArray {
        val b = Buf()
        b.u32(0)
        b.u16(0)
        b.u16(0)
        return b.bytes()
    }

    private fun gmhd(): ByteArray {
        val g = Buf()
        g.u32(0)
        g.u16(0)
        g.u16(0)
        g.u16(0)
        g.u16(0)
        g.u16(0)
        g.u16(0)
        return box("gmhd", box("gmin", g.bytes()))
    }

    private fun dinf(): ByteArray {
        val url = box("url ", be32(1))
        val drefBody = Buf()
        drefBody.u32(0)
        drefBody.u32(1)
        drefBody.bytes(url)
        return box("dinf", box("dref", drefBody.bytes()))
    }

    private fun stbl(entry: ByteArray): ByteArray {
        val stsdBody = Buf()
        stsdBody.u32(0)
        stsdBody.u32(1)
        stsdBody.bytes(entry)
        val empty = Buf()
        empty.u32(0)
        empty.u32(0)
        val stsz = Buf()
        stsz.u32(0)
        stsz.u32(0)
        stsz.u32(0)
        return box(
            "stbl",
            concat(
                listOf(
                    box("stsd", stsdBody.bytes()),
                    box("stts", empty.bytes()),
                    box("stsc", empty.bytes()),
                    box("stsz", stsz.bytes()),
                    box("stco", empty.bytes()),
                ),
            ),
        )
    }

    private fun visualEntry(fourcc: String, configType: String, config: ByteArray): ByteArray {
        val b = Buf()
        b.bytes(ByteArray(6))
        b.u16(1)
        b.u16(0)
        b.u16(0)
        b.u32(0)
        b.u32(0)
        b.u32(0)
        b.u16(width)
        b.u16(height)
        b.u32(0x00480000)
        b.u32(0x00480000)
        b.u32(0)
        b.u16(1)
        b.bytes(compressor(tool))
        b.u16(0x0018)
        b.u16(0xFFFF)
        b.bytes(box(configType, config))
        return box(fourcc, b.bytes())
    }

    private fun audioEntry(): ByteArray {
        val b = Buf()
        b.bytes(ByteArray(6))
        b.u16(1)
        b.u16(0)
        b.u16(0)
        b.u32(0)
        b.u16(1)
        b.u16(16)
        b.u16(0)
        b.u16(0)
        b.u32(sampleRate shl 16)
        b.bytes(esds(audioCsd))
        return box("mp4a", b.bytes())
    }

    private fun esds(asc: ByteArray): ByteArray {
        val specific = byteArrayOf(0x05, asc.size.toByte()) + asc
        val stream = Buf()
        stream.u8(0x40)
        stream.u8(0x15)
        stream.u8(0)
        stream.u8(0)
        stream.u8(0)
        stream.u32(128_000)
        stream.u32(128_000)
        stream.bytes(specific)
        val decoder = byteArrayOf(0x04, stream.size().toByte()) + stream.bytes()
        val sl = byteArrayOf(0x06, 0x01, 0x02)
        val esBody = Buf()
        esBody.u16(1)
        esBody.u8(0)
        esBody.bytes(decoder)
        esBody.bytes(sl)
        val es = byteArrayOf(0x03, esBody.size().toByte()) + esBody.bytes()
        val full = Buf()
        full.u32(0)
        full.bytes(es)
        return box("esds", full.bytes())
    }

    private fun tmcdEntry(): ByteArray {
        val b = Buf()
        b.bytes(ByteArray(6))
        b.u16(1)
        b.u32(0)
        b.u32(0)
        b.u32(frameRate)
        b.u32(1)
        b.u8(frameRate.coerceAtMost(255))
        b.u8(0)
        return box("tmcd", b.bytes())
    }

    private fun mvex(): ByteArray {
        return box("mvex", concat(listOf(trex(1, frameUs().toInt()), trex(2, 1024), trex(3, 1))))
    }

    private fun trex(id: Int, duration: Int): ByteArray {
        val b = Buf()
        b.u32(0)
        b.u32(id)
        b.u32(1)
        b.u32(duration)
        b.u32(0)
        b.u32(0)
        return box("trex", b.bytes())
    }

    private fun udta(): ByteArray {
        val parts = ArrayList<ByteArray>()
        parts.add(appleBox(byteArrayOf(0xA9.toByte(), 't'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte()), tool))
        val fix = location
        if (fix != null) {
            val text = String.format(java.util.Locale.US, "%+08.4f%+09.4f/", fix.first, fix.second)
            parts.add(appleBox(byteArrayOf(0xA9.toByte(), 'x'.code.toByte(), 'y'.code.toByte(), 'z'.code.toByte()), text))
        }
        return box("udta", concat(parts))
    }

    private fun appleBox(type: ByteArray, text: String): ByteArray {
        val bytes = text.encodeToByteArray()
        val n = bytes.size.coerceAtMost(0xFFFF)
        val body = ByteArray(4 + n)
        // Length then language. A fixed 0x15 in the length field cuts the tool name.
        body[0] = (n shr 8).toByte()
        body[1] = n.toByte()
        body[2] = 0
        body[3] = 0
        bytes.copyInto(body, 4, 0, n)
        val out = ByteArray(8 + body.size)
        writeBe32(out, 0, out.size)
        type.copyInto(out, 4)
        body.copyInto(out, 8)
        return out
    }

    private fun moof(tracks: List<TrackRun>): ByteArray {
        var cursor = 0
        val payloads = tracks.map { run ->
            val start = cursor
            cursor += run.pieces.sumOf { it.data.size }
            start to run
        }
        val trafs = ArrayList<ByteArray>()
        // moof size is known once trafs are built, but trafs need data offsets that depend on moof size.
        // Build with zero offsets, measure, then rebuild.
        val draft = trafsOf(payloads, 0)
        val mfhd = mfhd()
        val moofSize = 8 + mfhd.size + draft.sumOf { it.size }
        return box("moof", concat(listOf(mfhd) + trafsOf(payloads, moofSize)))
    }

    private fun trafsOf(payloads: List<Pair<Int, TrackRun>>, moofSize: Int): List<ByteArray> {
        return payloads.map { (start, run) ->
            val dataOffset = moofSize + 8 + start
            traf(run, dataOffset)
        }
    }

    private fun mfhd(): ByteArray {
        val b = Buf()
        b.u32(0)
        b.u32(sequence)
        return box("mfhd", b.bytes())
    }

    private fun traf(run: TrackRun, dataOffset: Int): ByteArray {
        return box("traf", concat(listOf(tfhd(run.trackId), tfdt(run.base), trun(run, dataOffset))))
    }

    private fun tfhd(trackId: Int): ByteArray {
        val b = Buf()
        b.u32(0x020000)
        b.u32(trackId)
        return box("tfhd", b.bytes())
    }

    private fun tfdt(base: Long): ByteArray {
        val b = Buf()
        b.u32(0x01000000)
        b.u64(base)
        return box("tfdt", b.bytes())
    }

    private fun trun(run: TrackRun, dataOffset: Int): ByteArray {
        val b = Buf()
        b.u32(0x000701)
        b.u32(run.pieces.size)
        b.u32(dataOffset)
        for (piece in run.pieces) {
            val duration = piece.duration.coerceIn(1, 0x7FFFFFFF)
            b.u32(duration)
            b.u32(piece.data.size)
            b.u32(piece.flags)
        }
        return box("trun", b.bytes())
    }

    private fun Sample.toPiece(timescale: Int): Piece {
        val duration = if (timescale == MICRO) {
            durationUs.coerceIn(1L, 0x7FFFFFFFL).toInt()
        } else {
            usToSamples(durationUs).coerceIn(1L, 0x7FFFFFFFL).toInt()
        }
        val chunks = splitDuration(data, duration, flags)
        return chunks[0]
    }

    private fun splitDuration(data: ByteArray, duration: Int, flags: Int): List<Piece> {
        if (duration <= 0x7FFFFFFF) return listOf(Piece(data, duration, flags))
        return listOf(Piece(data, 0x7FFFFFFF, flags))
    }
}

interface Mp4Out {
    fun position(): Long
    fun write(bytes: ByteArray)
    fun seek(position: Long)
}

private class Sample(val data: ByteArray, val ptsUs: Long, val flags: Int, val durationUs: Long) {
    fun copy(durationUs: Long) = Sample(data, ptsUs, flags, durationUs)
}

private class Piece(val data: ByteArray, val duration: Int, val flags: Int)

private class TrackRun(val trackId: Int, val timescale: Int, val base: Long, val pieces: List<Piece>)

private const val MICRO = 1_000_000

private fun matrix(degrees: Int, width: Int, height: Int): ByteArray {
    val values = when (degrees) {
        90 -> intArrayOf(0, 0x00010000, 0, -0x00010000, 0, 0, height shl 16, 0, 0x40000000)
        180 -> intArrayOf(-0x00010000, 0, 0, 0, -0x00010000, 0, width shl 16, height shl 16, 0x40000000)
        270 -> intArrayOf(0, -0x00010000, 0, 0x00010000, 0, 0, 0, width shl 16, 0x40000000)
        else -> intArrayOf(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000)
    }
    val out = ByteArray(36)
    for (i in values.indices) writeBe32(out, i * 4, values[i])
    return out
}

private class HeaderDuration(val at: Long, val timescale: Int)

/** Unsigned 32-bit seconds since 1904-01-01 UTC. Version 0. Not what these files write. */
internal fun version0Seconds(unixMs: Long): Long {
    val seconds = unixMs / 1000L + 2_082_844_800L
    if (seconds <= 0L) return 0L
    if (seconds >= 0x1_0000_0000L) return 0xFFFFFFFFL
    return seconds
}

/** Unsigned 64-bit seconds since 1904-01-01 UTC. Version 1. */
internal fun version1Seconds(unixMs: Long): Long {
    val seconds = unixMs / 1000L + 2_082_844_800L
    return if (seconds <= 0L) 0L else seconds
}

private fun fourccAt(bytes: ByteArray, at: Int, text: String): Boolean {
    if (at < 0 || at + 4 > bytes.size) return false
    val raw = text.encodeToByteArray()
    for (i in 0 until 4) {
        if (bytes[at + i] != raw[i]) return false
    }
    return true
}

private fun readU32(bytes: ByteArray, at: Int): Int {
    if (at < 0 || at + 4 > bytes.size) return 0
    return ((bytes[at].toInt() and 0xFF) shl 24) or
        ((bytes[at + 1].toInt() and 0xFF) shl 16) or
        ((bytes[at + 2].toInt() and 0xFF) shl 8) or
        (bytes[at + 3].toInt() and 0xFF)
}

/** mvhd version 1 duration, in milliseconds. Zero when the header is version 0 or empty. */
internal fun movieHeaderDurationMs(bytes: ByteArray): Long {
    var i = 0
    while (i + 36 < bytes.size) {
        if (fourccAt(bytes, i, "mvhd") && (bytes[i + 4].toInt() and 0xFF) == 1) {
            val scale = readU32(bytes, i + 24)
            if (scale <= 0) return 0L
            val duration = readU64(bytes, i + 28)
            return if (scale == 1000) duration else duration * 1000L / scale
        }
        i++
    }
    return 0L
}

private fun readU64(bytes: ByteArray, at: Int): Long {
    if (at < 0 || at + 8 > bytes.size) return 0L
    var value = 0L
    for (i in 0 until 8) {
        value = (value shl 8) or (bytes[at + i].toLong() and 0xFF)
    }
    return value
}

private fun compressor(name: String): ByteArray {
    val out = ByteArray(32)
    val bytes = name.encodeToByteArray()
    val n = minOf(bytes.size, 31)
    out[0] = n.toByte()
    bytes.copyInto(out, 1, 0, n)
    return out
}

private fun box(type: String, body: ByteArray): ByteArray {
    val out = ByteArray(8 + body.size)
    writeBe32(out, 0, out.size)
    val t = type.encodeToByteArray()
    for (i in 0 until 4) out[4 + i] = if (i < t.size) t[i] else ' '.code.toByte()
    body.copyInto(out, 8)
    return out
}

private fun be32(value: Int): ByteArray {
    val out = ByteArray(4)
    writeBe32(out, 0, value)
    return out
}

private fun concat(parts: List<ByteArray>): ByteArray {
    val out = ByteArray(parts.sumOf { it.size })
    var pos = 0
    for (part in parts) {
        part.copyInto(out, pos)
        pos += part.size
    }
    return out
}

private class Buf {
    private val parts = ArrayList<ByteArray>()
    private var length = 0
    fun u8(value: Int) = add(byteArrayOf(value.toByte()))
    fun u16(value: Int) {
        add(byteArrayOf((value shr 8).toByte(), value.toByte()))
    }
    fun u32(value: Int) = add(be32(value))
    fun u64(value: Long) {
        val out = ByteArray(8)
        var v = value
        for (i in 7 downTo 0) {
            out[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
        add(out)
    }
    fun fourcc(text: String) {
        val bytes = ByteArray(4)
        val raw = text.encodeToByteArray()
        for (i in 0 until 4) bytes[i] = if (i < raw.size) raw[i] else ' '.code.toByte()
        add(bytes)
    }
    fun bytes(value: ByteArray) = add(value)
    fun size(): Int = length
    fun bytes(): ByteArray = concat(parts)
    private fun add(value: ByteArray) {
        parts.add(value)
        length += value.size
    }
}
