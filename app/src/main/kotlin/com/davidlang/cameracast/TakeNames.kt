package com.davidlang.cameracast

import java.util.Locale

/** Empty, or only stripped characters, is the default. Spaces stay. The timestamp is added later. */
fun sanitizeBase(raw: String?): String {
    if (raw == null) return DEFAULT_BASE
    val cleaned = buildString {
        for (ch in raw.trim()) {
            if (ch.code < 32 || ch in FORBIDDEN) append('_') else append(ch)
        }
    }.trimStart('.').take(MAX_BASE).trim()
    return if (cleaned.isEmpty()) DEFAULT_BASE else cleaned
}

fun partFileName(base: String, stamp: String, part: Int): String {
    val n = part.coerceAtLeast(1)
    val width = if (n >= 100) 3 else 2
    return "$base-$stamp-${n.toString().padStart(width, '0')}.mp4"
}

fun sidecarStem(base: String, stamp: String): String = "$base-$stamp"

fun otioFileName(base: String, stamp: String): String = "${sidecarStem(base, stamp)}.otio"

fun syncWavFileName(base: String, stamp: String): String = "${sidecarStem(base, stamp)}-sync.wav"

/** Extra microphones, in the order they were opened. Not a track inside the movie. */
fun micWavFileName(base: String, stamp: String, index: Int): String {
    val n = index.coerceAtLeast(1)
    return "${sidecarStem(base, stamp)}-mic-${n.toString().padStart(2, '0')}.wav"
}

/** First thermal stretch has no extra number. Later stretches in the same take are -02, -03, …. */
fun temperatureFileName(base: String, stamp: String, index: Int): String {
    val stem = sidecarStem(base, stamp)
    val n = index.coerceAtLeast(1)
    return if (n == 1) "$stem-temperatures.raw" else "$stem-temperatures-${n.toString().padStart(2, '0')}.raw"
}

/**
 * 3.9 GiB on FAT, the split setting in decimal GB, and a container ceiling.
 * The fragmented writer has no 4 GiB cap of its own; the caller passes one when a muxer has it.
 */
fun partByteLimit(splitGb: Double, fatVolume: Boolean, containerLimit: Long = Long.MAX_VALUE): Long {
    val fat = if (fatVolume) FAT_LIMIT else Long.MAX_VALUE
    val setting = if (splitGb > 0.0) (splitGb * 1_000_000_000.0).toLong().coerceAtLeast(1L) else Long.MAX_VALUE
    val container = if (containerLimit > 0L) containerLimit else Long.MAX_VALUE
    return minOf(fat, setting, container)
}

fun filesystemIsFat(mountType: String): Boolean {
    val type = mountType.lowercase(Locale.US)
    return type == "vfat" || type == "msdos" || type == "fat" || type == "fat32"
}

/** Longest mount point that prefixes [path] wins. */
fun fatVolumeForPath(path: String, mounts: String): Boolean {
    var bestLen = -1
    var bestType = ""
    for (line in mounts.lineSequence()) {
        if (line.isBlank() || line.startsWith("#")) continue
        val parts = line.split(' ')
        if (parts.size < 3) continue
        val mount = parts[1].replace("\\040", " ")
        if (mount.isNotEmpty() && path.startsWith(mount) && mount.length > bestLen) {
            bestLen = mount.length
            bestType = parts[2]
        }
    }
    return filesystemIsFat(bestType)
}

const val DEFAULT_BASE = "CameraCast"
private const val MAX_BASE = 60
private const val FORBIDDEN = "/\\:*?\"<>|"
private val FAT_LIMIT = (3.9 * 1024.0 * 1024.0 * 1024.0).toLong()

fun autoVideoBitrate(width: Int, height: Int, fps: Int): Int {
    val rate = fps.coerceAtLeast(1)
    val bits = width.toLong().coerceAtLeast(1L) * height.toLong().coerceAtLeast(1L) * rate.toLong() * 12L / 100L
    return bits.coerceIn(500_000L, 80_000_000L).toInt()
}

fun chooseVideoBitrate(auto: Int, mode: String, customMbps: Double, minBps: Int, maxBps: Int): Int {
    val requested = when (mode) {
        "half" -> auto / 2
        "double" -> auto * 2
        "quad" -> auto * 4
        "custom" -> (customMbps * 1_000_000.0).toInt()
        else -> auto
    }
    val low = minBps.coerceAtLeast(1)
    val high = maxBps.coerceAtLeast(low)
    return requested.coerceIn(low, high)
}

fun chooseAudioBitrate(kbps: Int): Int {
    if (kbps <= 0) return 128_000
    return kbps.coerceIn(64, 256) * 1000
}

fun autoBitrateMode(mode: String): Boolean = mode.isEmpty() || mode == "auto"

fun storageFloorBytes(videoBitrateBps: Int): Long {
    val tenSeconds = videoBitrateBps.coerceAtLeast(0).toLong() * 10L / 8L
    return 50L * 1024L * 1024L + tenSeconds
}

/** About one second of live video, or one second per minute of pause, whichever is larger. */
fun pauseAllowanceBytes(liveBitrateBps: Int, pauseUs: Long): Long {
    if (pauseUs <= 0L) return Long.MAX_VALUE
    val perSecond = liveBitrateBps.coerceAtLeast(1).toLong() / 8L
    val proportional = perSecond * pauseUs / 60_000_000L
    return maxOf(perSecond, proportional)
}

fun pauseFitsBudget(pauseBytes: Long, liveBitrateBps: Int, pauseUs: Long): Boolean =
    pauseBytes <= pauseAllowanceBytes(liveBitrateBps, pauseUs)

fun megabytesPerMinute(videoBps: Int, audioBps: Int): Double {
    val bytes = (videoBps.coerceAtLeast(0).toLong() + audioBps.coerceAtLeast(0).toLong()) * 60L / 8L
    return bytes / (1024.0 * 1024.0)
}

data class EncoderChoice(val codec: String, val name: String, val hardware: Boolean, val mime: String)

fun hardwareEncoder(name: String, hardwareFlag: Boolean?): Boolean {
    if (hardwareFlag != null) return hardwareFlag
    val n = name.lowercase(Locale.US)
    if (n.startsWith("omx.google.")) return false
    if (n.startsWith("c2.android.")) return false
    return true
}

/** H.264 is always offered when any encoder exists. HEVC and AV1 only as hardware. */
fun codecsOffered(found: List<EncoderChoice>): List<EncoderChoice> {
    val h264 = found.filter { it.codec == "h264" }
    val h264Pick = h264.firstOrNull { it.hardware } ?: h264.firstOrNull()
    val extras = listOf("hevc", "av1").mapNotNull { codec ->
        found.firstOrNull { it.codec == codec && it.hardware }
    }
    return listOfNotNull(h264Pick) + extras
}

/** Keeps encoders that can record this camera size and frame rate. H.264 remains if none match. */
fun codecsForCamera(
    offered: List<EncoderChoice>,
    width: Int,
    height: Int,
    fps: Int,
    supports: (EncoderChoice, Int, Int, Int) -> Boolean,
): List<EncoderChoice> {
    if (width <= 0 || height <= 0) return offered
    val fit = offered.filter { supports(it, width, height, fps) }
    if (fit.isNotEmpty()) return fit
    val h264 = offered.filter { it.codec == "h264" }
    return h264.ifEmpty { offered.take(1) }
}

/** Rate control in display order, limited to modes the encoder actually supports. */
fun rateModesOffered(supported: Set<String>): List<String> {
    val kept = listOf("vbr", "cbr", "cq").filter { it in supported }
    return kept.ifEmpty { listOf("vbr") }
}

fun codecOrDefault(requested: String, offered: List<EncoderChoice>): String {
    if (offered.any { it.codec == requested }) return requested
    if (offered.any { it.codec == "h264" }) return "h264"
    return offered.firstOrNull()?.codec ?: "h264"
}

fun videoMime(codec: String): String = when (codec) {
    "hevc" -> "video/hevc"
    "av1" -> "video/av01"
    else -> "video/avc"
}

fun codecLabel(codec: String): String = when (codec) {
    "hevc" -> "HEVC"
    "av1" -> "AV1"
    else -> "H.264"
}

/** Names the Android codec. Never the app name. */
fun encodingTool(encoderName: String, codec: String): String {
    val label = codecLabel(codec)
    val name = encoderName.trim().ifEmpty { label }
    return "$name ($label)"
}

fun rateModeLabel(mode: String): String = when (mode) {
    "cbr" -> "CBR"
    "cq" -> "CQ"
    else -> "VBR"
}

fun settingsMarker(
    videoBps: Int,
    auto: Boolean,
    rateMode: String,
    tool: String,
    lens: String,
    audioBps: Int,
): String {
    val mbps = videoBps / 1_000_000.0
    val video = if (auto) {
        String.format(Locale.US, "%.0f Mbps requested (Auto)", mbps)
    } else {
        String.format(Locale.US, "%.0f Mbps requested", mbps)
    }
    val audio = audioBps / 1000
    return "Settings: video $video, ${rateModeLabel(rateMode)}, encoder $tool, lens $lens; audio $audio kbps"
}

fun lensNote(kind: String, focalMm: Float?, equivMm: Float?): String {
    if (focalMm == null || equivMm == null || focalMm <= 0f) return kind
    return kind + String.format(Locale.US, " %.1f mm (%.0f mm equiv.)", focalMm, equivMm)
}

fun lensKind(front: Boolean, intrinsic: Float, backIntrinsics: List<Float>): String {
    if (front) return "front"
    if (backIntrinsics.size <= 1) return "back"
    val min = backIntrinsics.min()
    val max = backIntrinsics.max()
    return when {
        intrinsic <= min + 0.05f && intrinsic < 0.95f -> "back wide"
        intrinsic >= max - 0.05f && intrinsic > 1.05f -> "back long"
        else -> "back"
    }
}

fun chooseFps(ranges: List<Pair<Int, Int>>): Int {
    if (ranges.isEmpty()) return 30
    if (ranges.any { 30 in it.first..it.second }) return 30
    return ranges.maxOf { it.second }.coerceAtLeast(1)
}

fun timecodeFrames(timeOfDayUs: Long, frameRate: Int): Long {
    val rate = frameRate.coerceAtLeast(1)
    val us = timeOfDayUs.coerceAtLeast(0L) % DAY_US
    return us * rate / 1_000_000L
}

fun freshFix(timeMs: Long, nowMs: Long): Boolean = timeMs in (nowMs - FIX_WINDOW_MS)..nowMs

fun videoQuarterTurns(sensorOrientation: Int, displayDegrees: Int, front: Boolean): Int {
    val display = ((displayDegrees % 360) + 360) % 360
    val sensor = ((sensorOrientation % 360) + 360) % 360
    // Adding the display on a front sensor turns a landscape picture upside down.
    val degrees = (sensor - display + 360) % 360
    return (degrees / 90) % 4
}

/** 180 from the start stays upright in the same frame. 90 and 270 need a new part. */
fun encoderExtraTurns(startDisplayDegrees: Int, currentDisplayDegrees: Int): Int {
    val delta = displayDelta(startDisplayDegrees, currentDisplayDegrees)
    return if (delta == 180) 2 else 0
}

fun rotationNeedsNewPart(startDisplayDegrees: Int, currentDisplayDegrees: Int): Boolean {
    val delta = displayDelta(startDisplayDegrees, currentDisplayDegrees)
    return delta == 90 || delta == 270
}

fun displayDelta(startDisplayDegrees: Int, currentDisplayDegrees: Int): Int {
    return (((currentDisplayDegrees - startDisplayDegrees) % 360) + 360) % 360
}

/** Early samples before the file opens, restamped so the part clock starts at zero. */
fun restampedVideoPts(frames: Int, frameUs: Long): LongArray {
    val step = frameUs.coerceAtLeast(1L)
    return LongArray(frames.coerceAtLeast(0)) { index -> index * step }
}

fun restampedAudioPts(frames: Int, sampleRate: Int): LongArray {
    val rate = sampleRate.coerceAtLeast(1)
    return LongArray(frames.coerceAtLeast(0)) { index -> index * 1024L * 1_000_000L / rate }
}

fun orientedSize(size: FrameSize, quarterTurns: Int): FrameSize {
    return if (quarterTurns % 2 == 0) size else FrameSize(size.height, size.width)
}

/**
 * The recording frame at the real sensor angle. An unknown angle keeps [onScreen]
 * and does not swap a 16:9 frame to 9:16 from a zero sensor.
 */
fun recordingDisplayFrame(
    recorded: FrameSize,
    sensorKnown: Boolean,
    sensorOrientation: Int,
    displayDegrees: Int,
    front: Boolean,
    onScreen: FrameSize?,
): FrameSize {
    if (!sensorKnown) return onScreen ?: recorded
    return orientedSize(recorded, videoQuarterTurns(sensorOrientation, displayDegrees, front))
}

private const val DAY_US = 24L * 60L * 60L * 1_000_000L
private const val FIX_WINDOW_MS = 120_000L
