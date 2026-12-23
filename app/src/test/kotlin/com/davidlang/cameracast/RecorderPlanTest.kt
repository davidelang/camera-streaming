package com.davidlang.cameracast

import android.content.pm.ActivityInfo
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderPlanTest {
    @Test
    fun cameraXIsTriedUnlessThisCameraAndSizeMissed() {
        val wide = FrameSize(1920, 1080)
        val other = FrameSize(1280, 720)
        assertEquals(CaptureDriver.CameraX, captureDriver(false))
        assertEquals(CaptureDriver.Camera2, captureDriver(true))
        val miss = missesAfterOpen(emptySet(), "0", wide, 1280, 720)
        assertEquals(setOf(missKey("0", 1920, 1080)), miss)
        assertTrue(sizesMatch(1920, 1080, wide.width, wide.height))
        assertEquals(emptySet<String>(), missesAfterOpen(emptySet(), "0", wide, 1920, 1080))
        assertFalse(miss.contains(missKey("1", 1920, 1080)))
        assertFalse(miss.contains(missKey("0", other.width, other.height)))
        assertEquals(emptySet<String>(), keptMisses("1", "build", "2", "build", miss))
        assertEquals(emptySet<String>(), keptMisses("1", "a", "1", "b", miss))
        assertEquals(miss, keptMisses("1", "a", "1", "a", miss))
    }

    @Test
    fun naming() {
        assertEquals("CameraCast", sanitizeBase("  "))
        assertEquals("CameraCast", sanitizeBase("..."))
        assertEquals("My Film", sanitizeBase("My Film"))
        assertEquals("A_B", sanitizeBase("A/B"))
        assertEquals("CameraCast-20261120-120000-01.mp4", partFileName("CameraCast", "20261120-120000", 1))
        assertEquals("CameraCast-20261120-120000-100.mp4", partFileName("CameraCast", "20261120-120000", 100))
    }

    @Test
    fun sizeAndStorage() {
        val fat = partByteLimit(0.0, fatVolume = true)
        assertEquals((3.9 * 1024.0 * 1024.0 * 1024.0).toLong(), fat)
        assertTrue(partByteLimit(1.0, true) < fat)
        assertEquals(2_000L, partByteLimit(1.0, false, containerLimit = 2_000L))
        assertTrue(filesystemIsFat("vfat"))
        assertFalse(filesystemIsFat("ext4"))
        val mounts = "/dev/block / ext4 rw 0 0\n/dev/sd /mnt/media vfat rw 0 0\n"
        assertTrue(fatVolumeForPath("/mnt/media/Movies", mounts))
        assertFalse(fatVolumeForPath("/Movies", mounts))
        assertTrue(sameRecordingSize(FrameSize(1920, 1080), FrameSize(1920, 1080)))
        assertFalse(sameRecordingSize(FrameSize(1920, 1080), FrameSize(1280, 720)))
        val live = autoVideoBitrate(1920, 1080, 30)
        assertEquals(50L * 1024L * 1024L + live.toLong() * 10L / 8L, storageFloorBytes(live))
    }

    @Test
    fun pauseBudget() {
        val live = autoVideoBitrate(1920, 1080, 30)
        assertTrue(pauseFitsBudget(live.toLong() / 8L, live, 60_000_000L))
        assertFalse(pauseFitsBudget(live.toLong() * 60L / 8L, live, 60_000_000L))
    }

    @Test
    fun codecsAndRateModes() {
        val soft = EncoderChoice("h264", "OMX.google.h264.encoder", hardware = false, mime = "video/avc")
        val hard = EncoderChoice("h264", "c2.qti.avc.encoder", hardware = true, mime = "video/avc")
        val hevc = EncoderChoice("hevc", "c2.qti.hevc.encoder", hardware = true, mime = "video/hevc")
        val av1soft = EncoderChoice("av1", "c2.android.av1.encoder", hardware = false, mime = "video/av01")
        val offered = codecsOffered(listOf(soft, hard, hevc, av1soft))
        assertEquals(listOf("h264", "hevc"), offered.map { it.codec })
        assertEquals("c2.qti.avc.encoder", offered.first().name)
        assertEquals("h264", codecOrDefault("av1", offered))
        val cameraFit = codecsForCamera(offered, 1920, 1080, 30) { choice, _, _, _ -> choice.codec == "h264" }
        assertEquals(listOf("h264"), cameraFit.map { it.codec })
        assertEquals(listOf("vbr", "cbr"), rateModesOffered(setOf("cbr", "vbr", "unused")))
        assertEquals(listOf("vbr"), rateModesOffered(emptySet()))
    }

    @Test
    fun bitrate() {
        val auto = autoVideoBitrate(1920, 1080, 30)
        assertEquals(auto, chooseVideoBitrate(auto, "auto", 1.0, 100_000, 50_000_000))
        assertEquals(auto * 2, chooseVideoBitrate(auto, "double", 1.0, 100_000, 50_000_000))
        assertEquals(128_000, chooseAudioBitrate(0))
        assertEquals(64_000, chooseAudioBitrate(32))
    }

    @Test
    fun orientationSetting() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activityOrientation(ORI_LANDSCAPE, live = true, null))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LOCKED, activityOrientation(ORI_LANDSCAPE_LOCK, live = true, null))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activityOrientation(ORI_LANDSCAPE_LOCK, live = false, null))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, activityOrientation(ORI_EXTERNAL, live = true, false))
    }

    @Test
    fun airPlayLiveLocksOrientation() {
        val live = orientationLive(
            recordingOrPaused = false,
            presentationShowing = false,
            airPlayLive = true,
            mirrorUp = false,
            foreground = true,
        )
        assertTrue(live)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LOCKED,
            activityOrientation(ORI_LANDSCAPE_LOCK, live, null),
        )
        assertFalse(
            orientationLive(
                recordingOrPaused = false,
                presentationShowing = false,
                airPlayLive = false,
                mirrorUp = false,
                foreground = true,
            ),
        )
        val dlna = orientationLive(
            recordingOrPaused = false,
            presentationShowing = false,
            airPlayLive = false,
            mirrorUp = false,
            foreground = true,
            dlnaLive = true,
        )
        assertTrue(dlna)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LOCKED,
            activityOrientation(ORI_LANDSCAPE_LOCK, dlna, null),
        )
    }

    @Test
    fun recordedFrameOrientation() {
        assertEquals(2, encoderExtraTurns(0, 180))
        assertEquals(0, encoderExtraTurns(0, 90))
        assertEquals(videoQuarterTurns(90, 90, false), videoQuarterTurns(90, 90, true))
        assertEquals(0, videoQuarterTurns(90, 90, true))
        assertEquals(videoQuarterTurns(270, 0, false), videoQuarterTurns(270, 0, true))
        assertTrue(rotationNeedsNewPart(0, 90))
        assertTrue(rotationNeedsNewPart(0, 270))
        assertFalse(rotationNeedsNewPart(0, 180))
        assertFalse(rotationNeedsNewPart(90, 90))
        assertEquals(FrameSize(1080, 1920), orientedSize(FrameSize(1920, 1080), 1))
        val wide = FrameSize(1920, 1080)
        assertEquals(wide, recordingDisplayFrame(wide, false, 0, 90, false, wide))
        assertEquals(wide, recordingDisplayFrame(wide, false, 0, 90, false, null))
        assertEquals(FrameSize(1080, 1920), recordingDisplayFrame(wide, true, 0, 90, false, wide))
        assertEquals(wide, recordingDisplayFrame(wide, true, 90, 90, false, FrameSize(1080, 1920)))
    }

    @Test
    fun timecode() {
        assertEquals(30L * 30L, timecodeFrames(30_000_000L, 30))
        assertTrue(freshFix(1_000L, 10_000L))
        assertFalse(freshFix(1_000L, 200_000L))
    }

    @Test
    fun frameTiming() {
        assertEquals(30, chooseFps(listOf(15 to 30, 30 to 30)))
        assertEquals(0L, restampedVideoPts(2, 33_333L)[0])
        assertEquals(33_333L, restampedVideoPts(2, 33_333L)[1])
        assertEquals(0L, restampedAudioPts(2, 48_000)[0])
        assertEquals(1024L * 1_000_000L / 48_000L, restampedAudioPts(2, 48_000)[1])
    }

    @Test
    fun keepMicFrameDropsAtTheCap() {
        assertTrue(keepMicFrame(MIC_QUEUE_CAP - 1))
        assertFalse(keepMicFrame(MIC_QUEUE_CAP))
    }

    @Test
    fun adoptReportedZoomMatchesTheRequest() {
        assertTrue(adoptReportedZoom(2f, 2f))
        assertFalse(adoptReportedZoom(2f, 1f))
        assertTrue(adoptReportedZoom(2f, 4f))
    }

    @Test
    fun otioStructure() {
        val part = OtioPart(
            fileName = "CameraCast-20261120-120000-01.mp4",
            durationUs = 2_000_000L,
            startOfDayUs = 30_000_000L,
            gapBeforeUs = 1_500_000L,
            lost = false,
            lostReason = null,
            markers = listOf(
                OtioMarker(0, settingsMarker(17_000_000, true, "vbr", "c2.qti.avc.encoder (H.264)", "back wide", 128_000)),
                OtioMarker(0, syncMarkerName(mic = true, estimated = true)),
            ),
            frameRate = 30,
        )
        val root = jsonObject(
            buildOtio(
                "CameraCast-20261120-120000",
                listOf(part),
                "CameraCast-20261120-120000-sync.wav",
                syncOffsetUs = 200_000L,
                api29Plus = true,
                takeStartOfDayUs = 30_000_000L,
            ),
        )
        assertEquals("Timeline.1", root["OTIO_SCHEMA"])
        val urls = targetUrls(root)
        assertTrue(urls.contains("../../Movies/Camera%20Cast/CameraCast-20261120-120000-01.mp4"))
        assertTrue(urls.contains("CameraCast-20261120-120000-sync.wav"))
        val video = jsonList(jsonObject(root["tracks"])["children"]).map { jsonObject(it) }
            .first { it["name"] == "Video" }
        val children = jsonList(video["children"]).map { jsonObject(it) }
        val gap = children.first { it["OTIO_SCHEMA"] == "Gap.1" }
        val gapDuration = jsonObject(jsonObject(gap["source_range"])["duration"])
        assertEquals(45L, gapDuration["value"])
        assertEquals(30L, gapDuration["rate"])
        val clip = children.first { it["OTIO_SCHEMA"] == "Clip.1" }
        val markers = jsonList(clip["markers"]).map { jsonObject(it) }
        assertEquals(1, markers.size)
        val marked = jsonObject(jsonObject(markers[0]["marked_range"])["start_time"])
        assertEquals(900L, marked["value"])
        assertEquals(30L, marked["rate"])
        val joined = coalesceMarkers(listOf(OtioMarker(0, "A"), OtioMarker(0, "B"), OtioMarker(3, "C")))
        assertEquals(listOf(OtioMarker(0, "A; B"), OtioMarker(3, "C")), joined)
        assertEquals("My%20Film.mp4", otioMovieUrl(false, "My Film.mp4"))
        val keys = jsonKeys(root)
        assertFalse(keys.any { it.equals("gps", ignoreCase = true) })
        assertFalse(keys.any { it.equals("latitude", ignoreCase = true) })
        assertFalse(keys.any { it.equals("longitude", ignoreCase = true) })
        assertFalse(keys.any { it.equals("location", ignoreCase = true) })
    }

    @Test
    fun chirpPlacement() {
        val heard = ShortArray(Chirp.SAMPLE_RATE * 3)
        val at = Chirp.SAMPLE_RATE + 250
        Chirp.markPcm().copyInto(heard, at)
        assertEquals(at, Chirp.findChirpStart(heard, Chirp.SAMPLE_RATE))
        val quiet = ShortArray(heard.size)
        for (i in Chirp.markPcm().indices) quiet[at + i] = (Chirp.markPcm()[i] / 4).toShort()
        assertEquals(at, Chirp.findChirpStart(quiet, Chirp.SAMPLE_RATE))
        val late = ShortArray(Chirp.SAMPLE_RATE * 4)
        Chirp.markPcm().copyInto(late, Chirp.SAMPLE_RATE * 3)
        assertEquals(null, Chirp.findChirpStart(late, 0))
        assertEquals(null, Chirp.findChirpStart(ShortArray(Chirp.SAMPLE_RATE * 2), Chirp.SAMPLE_RATE))
        assertEquals(at.toLong() to false, syncPlacement(true, at, Chirp.SAMPLE_RATE, 0L))
        assertEquals(Chirp.SAMPLE_RATE.toLong() to true, syncPlacement(true, null, Chirp.SAMPLE_RATE, 0L))
        assertEquals(0L to false, syncPlacement(false, null, Chirp.SAMPLE_RATE, 0L))
    }

    @Test
    fun syncWavLeadsTheChirpAndCarriesTimeOfDay() {
        val chirp = ShortArray(48) { if (it == 0) 1000 else 0 }
        val wav = syncWav(chirp, 48_000, 48_000L, "2026-11-20", "12:00:00")
        assertEquals("RIFF", String(wav, 0, 4, StandardCharsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, StandardCharsets.US_ASCII))
        val bext = riffChunk(wav, "bext")
        assertEquals("2026-11-20", asciiField(bext, 320, 10))
        assertEquals("12:00:00", asciiField(bext, 330, 8))
        assertEquals(48_000L, le64(bext, 338))
        assertTrue(wavDataStartsWithSilence(wav, 48_000))
        assertEquals(1000, wavSample(wav, 48_000))
    }

    @Test
    fun fragmentedFileHasTimecodeToolAndEditList() {
        val out = MemOut()
        val mp4 = FragmentedMp4(out)
        val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0, 0x1F, 0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x06, 0xE2.toByte())
        mp4.configure(
            width = 320,
            height = 240,
            frameRate = 30,
            rotationDegrees = 90,
            codec = "h264",
            videoCsd = videoConfig("h264", sps, null),
            audioCsd = aacAudioSpecificConfig(48_000, 1),
            audioDelaySamples = 1024,
            sampleRate = 48_000,
            tool = "c2.qti.avc.encoder (H.264)",
            location = 37.4210 to -122.0840,
            firstFrameTimeUs = 30_000_000L,
            creationUnixMs = 1_763_000_000_000L,
        )
        mp4.start()
        val frame = lengthPrefixedSample(byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22))
        mp4.writeVideo(frame, 0L, true)
        mp4.writeVideo(frame, 33_333L, false)
        mp4.writeAudio(byteArrayOf(0x11, 0x22, 0x33), 0L)
        mp4.writeAudio(byteArrayOf(0x11, 0x22, 0x33), 21_333L)
        mp4.finish()
        val bytes = out.toByteArray()
        assertTrue(boxesFit(bytes))
        val types = boxTypes(bytes)
        for (name in listOf("ftyp", "moov", "moof", "mdat", "tmcd", "elst")) {
            assertTrue(name, name in types)
        }
        assertEquals("c2.qti.avc.encoder (H.264)", udtaText(bytes, appleFourcc("too")))
        assertEquals("+37.4210-122.0840/", udtaText(bytes, appleFourcc("xyz")))
        assertTrue(editDurationMs(bytes) in 1..10_000)
        assertEquals(1_763_000_000L + 2_082_844_800L, mvhdCreation(bytes))
        assertTrue(headerVersionsAre1(bytes))
        assertEquals(mp4.mediaEndUs() / 1000L, movieHeaderDurationMs(bytes))
        assertTrue(mp4.mediaEndUs() > 0L)
        val past2040 = 2_212_122_496_000L + 86_400_000L
        assertEquals(0xFFFFFFFFL, version0Seconds(past2040))
        assertTrue(version1Seconds(past2040) > 0xFFFFFFFFL)
        assertTrue(compressorStaysInItsField(bytes))
        assertTrue(timecodeSampleDuration(bytes) >= 2)
    }

    @Test
    fun longToolNameFitsWithoutSpilling() {
        val out = MemOut()
        val mp4 = FragmentedMp4(out)
        val tool = "OMX.MTK.VIDEO.ENCODER.AVC (H.264)"
        mp4.configure(
            width = 320,
            height = 240,
            frameRate = 30,
            rotationDegrees = 0,
            codec = "h264",
            videoCsd = videoConfig("h264", byteArrayOf(0x67, 0x42), null),
            audioCsd = aacAudioSpecificConfig(48_000, 1),
            audioDelaySamples = 0,
            sampleRate = 48_000,
            tool = tool,
            location = null,
            firstFrameTimeUs = 0L,
            creationUnixMs = 1_763_000_000_000L,
        )
        mp4.start()
        val frame = lengthPrefixedSample(byteArrayOf(0x65, 0x11))
        mp4.writeVideo(frame, 0L, true)
        mp4.writeAudio(byteArrayOf(0x11), 0L)
        mp4.writeAudio(byteArrayOf(0x11), 5_000_000L)
        mp4.finish()
        val bytes = out.toByteArray()
        assertTrue(boxesFit(bytes))
        assertEquals(tool, udtaText(bytes, byteArrayOf(0xA9.toByte(), 't'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte())))
        assertTrue(compressorStaysInItsField(bytes))
        val frameUs = 1_000_000L / 30
        assertEquals(frameUs, mp4.mediaEndUs())
    }

    @Test
    fun checkpointWritesTheRealEditDuration() {
        val out = MemOut()
        val mp4 = FragmentedMp4(out)
        mp4.configure(
            width = 320,
            height = 240,
            frameRate = 30,
            rotationDegrees = 0,
            codec = "h264",
            videoCsd = videoConfig("h264", byteArrayOf(0x67, 0x42), null),
            audioCsd = aacAudioSpecificConfig(48_000, 1),
            audioDelaySamples = 0,
            sampleRate = 48_000,
            tool = "c2.qti.avc.encoder (H.264)",
            location = null,
            firstFrameTimeUs = 0L,
            creationUnixMs = 1_763_000_000_000L,
        )
        mp4.start()
        assertEquals(0x7FFFFFFF, editDurationMs(out.toByteArray()))
        val frame = lengthPrefixedSample(byteArrayOf(0x65, 0x11))
        mp4.writeVideo(frame, 0L, true)
        mp4.writeAudio(byteArrayOf(0x21, 0x22), 0L)
        mp4.checkpoint()
        val sealed = editDurationMs(out.toByteArray())
        assertTrue(sealed in 1..10_000)
        mp4.stretchOpen(2_000_000L, 2_000_000L)
        mp4.checkpoint()
        val held = editDurationMs(out.toByteArray())
        assertTrue(held in 2_000..2_100)
        assertTrue(boxesFit(out.toByteArray()))
    }

    @Test
    fun eachPartStartsOnASyncSample() {
        assertEquals(PartVideoAdmit.DropKick, partVideoAdmit(dropKick = true, awaitSync = true, key = true))
        assertEquals(PartVideoAdmit.WaitForSync, partVideoAdmit(dropKick = false, awaitSync = true, key = false))
        assertEquals(PartVideoAdmit.Write, partVideoAdmit(dropKick = false, awaitSync = true, key = true))
        assertEquals(PartVideoAdmit.Write, partVideoAdmit(dropKick = false, awaitSync = false, key = false))
    }

    @Test
    fun stoppedPauseStaysInThePartDuration() {
        val out = MemOut()
        val mp4 = FragmentedMp4(out)
        mp4.configure(
            width = 320,
            height = 240,
            frameRate = 30,
            rotationDegrees = 0,
            codec = "h264",
            videoCsd = videoConfig("h264", byteArrayOf(0x67, 0x42), null),
            audioCsd = aacAudioSpecificConfig(48_000, 1),
            audioDelaySamples = 0,
            sampleRate = 48_000,
            tool = "c2.qti.avc.encoder (H.264)",
            location = null,
            firstFrameTimeUs = 0L,
            creationUnixMs = 1_763_000_000_000L,
        )
        mp4.start()
        val frameUs = 1_000_000L / 30
        val frame = lengthPrefixedSample(byteArrayOf(0x65, 0x11))
        mp4.writeVideo(frame, 0L, true)
        mp4.writeVideo(frame, frameUs, false)
        mp4.writeAudio(byteArrayOf(0x21), 0L)
        mp4.writeAudio(byteArrayOf(0x21), 21_333L)
        assertEquals(frameUs + frameUs, mp4.mediaEndUs())
        mp4.stretchOpen(2_000_000L, 2_000_000L)
        assertEquals(frameUs + 2_000_000L, mp4.mediaEndUs())
        assertEquals(frameUs + 2_000_000L, partDurationUs(mp4.mediaEndUs(), frameUs))
        mp4.checkpoint()
        assertEquals(frameUs + 2_000_000L, mp4.mediaEndUs())
        mp4.stretchOpen(3_000_000L, 3_000_000L)
        assertEquals(frameUs + 3_000_000L, mp4.mediaEndUs())
        assertEquals(frameUs + 3_000_000L, partDurationUs(mp4.mediaEndUs(), frameUs))
        assertEquals(frameUs, partDurationUs(0L, frameUs))
        assertTrue(boxesFit(out.toByteArray()))
    }
}

private class MemOut : Mp4Out {
    private val data = ArrayList<Byte>()
    private var pos = 0

    override fun position(): Long = pos.toLong()

    override fun write(bytes: ByteArray) {
        while (data.size < pos + bytes.size) data.add(0)
        for (b in bytes) data[pos++] = b
    }

    override fun seek(position: Long) {
        pos = position.toInt()
    }

    fun toByteArray(): ByteArray = data.toByteArray()
}

private fun mvhdCreation(bytes: ByteArray): Long {
    val at = indexOf(bytes, "mvhd".encodeToByteArray())
    if (at < 0 || (bytes[at + 4].toInt() and 0xFF) != 1) return -1
    return u64(bytes, at + 8)
}

private fun headerVersionsAre1(bytes: ByteArray): Boolean {
    for (name in arrayOf("mvhd", "tkhd", "mdhd")) {
        var pos = 0
        var found = false
        while (pos < bytes.size) {
            val at = indexOf(bytes, name.encodeToByteArray(), pos)
            if (at < 0 || at + 4 >= bytes.size) break
            if ((bytes[at + 4].toInt() and 0xFF) != 1) return false
            found = true
            pos = at + 4
        }
        if (!found) return false
    }
    return true
}

private fun u64(bytes: ByteArray, at: Int): Long {
    var value = 0L
    for (i in 0 until 8) value = (value shl 8) or (bytes[at + i].toLong() and 0xFF)
    return value
}

private fun udtaText(bytes: ByteArray, type: ByteArray): String? {
    var pos = 0
    while (pos + 8 < bytes.size) {
        val at = indexOf(bytes, type, pos)
        if (at < 0 || at + 8 > bytes.size) return null
        val n = ((bytes[at + 4].toInt() and 0xFF) shl 8) or (bytes[at + 5].toInt() and 0xFF)
        if (at + 8 + n > bytes.size) return null
        return String(bytes, at + 8, n, StandardCharsets.ISO_8859_1)
    }
    return null
}

private fun compressorStaysInItsField(bytes: ByteArray): Boolean {
    val at = indexOf(bytes, "avc1".encodeToByteArray())
    if (at < 0) return false
    val name = at + 46
    if (name + 36 > bytes.size) return false
    val len = bytes[name].toInt() and 0xFF
    if (len > 31) return false
    return bytes[name + 32] == 0.toByte() &&
        bytes[name + 33] == 0x18.toByte() &&
        bytes[name + 34] == 0xFF.toByte() &&
        bytes[name + 35] == 0xFF.toByte()
}

private fun timecodeSampleDuration(bytes: ByteArray): Int {
    var pos = 0
    while (pos + 16 < bytes.size) {
        val tfhd = indexOf(bytes, "tfhd".encodeToByteArray(), pos)
        if (tfhd < 0 || tfhd + 12 > bytes.size) return -1
        val track = u32(bytes, tfhd + 8).toInt()
        if (track == 3) {
            val trun = indexOf(bytes, "trun".encodeToByteArray(), tfhd)
            if (trun < 0 || trun + 20 > bytes.size) return -1
            val flags = u32(bytes, trun + 4)
            var at = trun + 12
            if (flags and 1L != 0L) at += 4
            if (at + 4 > bytes.size) return -1
            return u32(bytes, at).toInt()
        }
        pos = tfhd + 4
    }
    return -1
}

private fun indexOf(bytes: ByteArray, needle: ByteArray, start: Int = 0): Int {
    if (needle.isEmpty() || start < 0) return -1
    var i = start
    while (i + needle.size <= bytes.size) {
        var ok = true
        for (n in needle.indices) {
            if (bytes[i + n] != needle[n]) {
                ok = false
                break
            }
        }
        if (ok) return i
        i++
    }
    return -1
}

private fun u32(bytes: ByteArray, at: Int): Long {
    return ((bytes[at].toLong() and 0xFF) shl 24) or
        ((bytes[at + 1].toLong() and 0xFF) shl 16) or
        ((bytes[at + 2].toLong() and 0xFF) shl 8) or
        (bytes[at + 3].toLong() and 0xFF)
}

private fun editDurationMs(bytes: ByteArray): Int {
    for (i in 4 until bytes.size - 16) {
        if (bytes[i] == 'e'.code.toByte() && bytes[i + 1] == 'l'.code.toByte() &&
            bytes[i + 2] == 's'.code.toByte() && bytes[i + 3] == 't'.code.toByte()
        ) {
            val at = i + 12
            return ((bytes[at].toInt() and 0xFF) shl 24) or
                ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                ((bytes[at + 2].toInt() and 0xFF) shl 8) or
                (bytes[at + 3].toInt() and 0xFF)
        }
    }
    return -1
}

private fun boxesFit(bytes: ByteArray): Boolean {
    return try {
        walk(bytes, 0, bytes.size)
        true
    } catch (_: IllegalStateException) {
        false
    }
}

private fun walk(bytes: ByteArray, start: Int, end: Int) {
    var pos = start
    while (pos + 8 <= end) {
        val size = ((bytes[pos].toInt() and 0xFF) shl 24) or
            ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
            ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
            (bytes[pos + 3].toInt() and 0xFF)
        if (size < 8 || pos + size > end) error("box $size at $pos end $end")
        val type = String(bytes, pos + 4, 4, StandardCharsets.ISO_8859_1)
        if (type in NESTED) walk(bytes, pos + 8, pos + size)
        pos += size
    }
    if (pos != end) error("tail $pos $end")
}

private val NESTED = setOf("moov", "trak", "mdia", "minf", "stbl", "dinf", "moof", "traf", "udta", "edts", "gmhd", "mvex")

private fun boxTypes(bytes: ByteArray): Set<String> {
    val found = HashSet<String>()
    collectBoxes(bytes, 0, bytes.size, found)
    return found
}

private fun collectBoxes(bytes: ByteArray, start: Int, end: Int, found: MutableSet<String>) {
    var pos = start
    while (pos + 8 <= end) {
        val size = u32(bytes, pos).toInt()
        if (size < 8 || pos + size > end) return
        val type = String(bytes, pos + 4, 4, StandardCharsets.ISO_8859_1)
        found.add(type)
        val body = pos + 8
        val bodyEnd = pos + size
        if (type in NESTED) collectBoxes(bytes, body, bodyEnd, found)
        if (type == "stsd" && body + 8 <= bodyEnd) collectBoxes(bytes, body + 8, bodyEnd, found)
        pos += size
    }
}

private fun appleFourcc(three: String): ByteArray {
    val raw = three.encodeToByteArray()
    return byteArrayOf(0xA9.toByte(), raw[0], raw[1], raw[2])
}

/** Unsigned 32-bit seconds since 1904-01-01 UTC. Version 0. Not what these files write. */
private fun version0Seconds(unixMs: Long): Long {
    val seconds = unixMs / 1000L + 2_082_844_800L
    if (seconds <= 0L) return 0L
    if (seconds >= 0x1_0000_0000L) return 0xFFFFFFFFL
    return seconds
}

private fun riffChunk(wav: ByteArray, id: String): ByteArray {
    var pos = 12
    while (pos + 8 <= wav.size) {
        val name = String(wav, pos, 4, StandardCharsets.US_ASCII)
        val size = le32(wav, pos + 4)
        if (name == id) return wav.copyOfRange(pos + 8, pos + 8 + size)
        pos += 8 + size + (size and 1)
    }
    error("missing $id")
}

private fun asciiField(bytes: ByteArray, offset: Int, length: Int): String {
    return String(bytes, offset, length, StandardCharsets.US_ASCII).trimEnd('\u0000')
}

private fun le32(bytes: ByteArray, pos: Int): Int {
    return (bytes[pos].toInt() and 0xFF) or
        ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
        ((bytes[pos + 2].toInt() and 0xFF) shl 16) or
        ((bytes[pos + 3].toInt() and 0xFF) shl 24)
}

private fun le64(bytes: ByteArray, pos: Int): Long {
    var value = 0L
    for (i in 0 until 8) value = value or ((bytes[pos + i].toLong() and 0xFF) shl (8 * i))
    return value
}

private fun wavDataStartsWithSilence(wav: ByteArray, sampleRate: Int): Boolean {
    val data = dataOffset(wav)
    if (data < 0) return false
    val samples = sampleRate.coerceAtLeast(1)
    if (data + samples * 2 > wav.size) return false
    for (i in 0 until samples) {
        if (wav[data + i * 2] != 0.toByte() || wav[data + i * 2 + 1] != 0.toByte()) return false
    }
    return true
}

private fun wavSample(wav: ByteArray, index: Int): Int {
    val data = dataOffset(wav)
    if (data < 0) return 0
    val pos = data + index * 2
    if (pos + 1 >= wav.size) return 0
    val lo = wav[pos].toInt() and 0xFF
    val hi = wav[pos + 1].toInt()
    return (hi shl 8) or lo
}

private fun dataOffset(wav: ByteArray): Int {
    var pos = 12
    while (pos + 8 <= wav.size) {
        val id = String(wav, pos, 4, Charsets.US_ASCII)
        val size = le32(wav, pos + 4)
        if (id == "data") return pos + 8
        pos += 8 + size + (size and 1)
    }
    return -1
}

private fun jsonObject(text: String): Map<String, Any?> = JsonCursor(text).parseObject()

@Suppress("UNCHECKED_CAST")
private fun jsonObject(node: Any?): Map<String, Any?> = node as Map<String, Any?>

@Suppress("UNCHECKED_CAST")
private fun jsonList(node: Any?): List<Any?> = node as List<Any?>

private fun targetUrls(node: Any?, out: MutableList<String> = ArrayList()): List<String> {
    when (node) {
        is Map<*, *> -> {
            val url = node["target_url"]
            if (url is String) out.add(url)
            for (child in node.values) targetUrls(child, out)
        }
        is List<*> -> for (child in node) targetUrls(child, out)
    }
    return out
}

private fun jsonKeys(node: Any?, out: MutableSet<String> = HashSet()): Set<String> {
    when (node) {
        is Map<*, *> -> {
            for ((key, child) in node) {
                out.add(key as String)
                jsonKeys(child, out)
            }
        }
        is List<*> -> for (child in node) jsonKeys(child, out)
    }
    return out
}

private class JsonCursor(private val text: String) {
    private var i = 0

    fun parseObject(): Map<String, Any?> {
        val value = readObject()
        skip()
        if (i != text.length) error("trailing json")
        return value
    }

    private fun readValue(): Any? {
        skip()
        return when (text[i]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> readLong()
        }
    }

    private fun readObject(): Map<String, Any?> {
        expect('{')
        val map = LinkedHashMap<String, Any?>()
        skip()
        if (text[i] == '}') {
            i++
            return map
        }
        while (true) {
            val key = readString()
            skip()
            expect(':')
            map[key] = readValue()
            skip()
            when (text[i]) {
                ',' -> i++
                '}' -> {
                    i++
                    return map
                }
                else -> error("json object")
            }
        }
    }

    private fun readArray(): List<Any?> {
        expect('[')
        val list = ArrayList<Any?>()
        skip()
        if (text[i] == ']') {
            i++
            return list
        }
        while (true) {
            list.add(readValue())
            skip()
            when (text[i]) {
                ',' -> i++
                ']' -> {
                    i++
                    return list
                }
                else -> error("json array")
            }
        }
    }

    private fun readString(): String {
        expect('"')
        val out = StringBuilder()
        while (i < text.length) {
            val ch = text[i]
            when (ch) {
                '"' -> {
                    i++
                    return out.toString()
                }
                '\\' -> {
                    i++
                    when (val escaped = text[i++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            val hex = text.substring(i, i + 4)
                            i += 4
                            out.append(hex.toInt(16).toChar())
                        }
                        else -> error("json escape")
                    }
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        error("json string")
    }

    private fun readLong(): Long {
        val start = i
        if (text[i] == '-') i++
        if (i >= text.length || !text[i].isDigit()) error("json number")
        while (i < text.length && text[i].isDigit()) i++
        return text.substring(start, i).toLong()
    }

    private fun literal(word: String, value: Any?): Any? {
        if (!text.startsWith(word, i)) error("json literal")
        i += word.length
        return value
    }

    private fun expect(ch: Char) {
        skip()
        if (text[i] != ch) error("expected $ch")
        i++
    }

    private fun skip() {
        while (i < text.length && text[i].isWhitespace()) i++
    }
}
