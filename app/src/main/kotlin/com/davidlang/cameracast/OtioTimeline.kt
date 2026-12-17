package com.davidlang.cameracast

import java.util.Locale

data class OtioMarker(val frame: Long, val name: String)

data class OtioPart(
    val fileName: String,
    val durationUs: Long,
    val startOfDayUs: Long,
    val gapBeforeUs: Long,
    val lost: Boolean,
    val lostReason: String?,
    val markers: List<OtioMarker>,
    val frameRate: Int,
)

/** One extra microphone WAV. [durationUs] is how much of the take it covers, from the start. */
data class OtioMicFile(val fileName: String, val durationUs: Long, val label: String)

/** One slice of a thermal stretch's greyscale file. [startUs] is its place in the take. */
data class OtioTemperature(
    val fileName: String,
    val sourceStart: Long,
    val frames: Long,
    val availableFrames: Long,
    val startUs: Long,
    val frameRate: Int,
)

fun syncMarkerName(mic: Boolean, estimated: Boolean): String = when {
    !mic -> "Sync chirp (digital, mic off)"
    estimated -> "Sync chirp (estimated)"
    else -> "Sync chirp"
}

/** Microphone hits use the found sample. A miss stays on the playback-time estimate. */
fun syncPlacement(mic: Boolean, foundSample: Int?, expectedSample: Int, fallbackMs: Long): Pair<Long, Boolean> {
    if (!mic) return Chirp.offsetSamples(fallbackMs) to false
    if (foundSample != null && foundSample >= 0) return foundSample.toLong() to false
    val estimate = if (expectedSample >= 0) expectedSample.toLong() else Chirp.offsetSamples(fallbackMs)
    return estimate to true
}

fun lostMarkerName(gapUs: Long, reason: String): String {
    val seconds = gapUs.coerceAtLeast(0L) / 1_000_000.0
    return String.format(Locale.US, "Lost %.1f s (%s)", seconds, reason)
}

fun coalesceMarkers(markers: List<OtioMarker>): List<OtioMarker> {
    if (markers.isEmpty()) return markers
    return markers.groupBy { it.frame.coerceAtLeast(0L) }
        .toSortedMap()
        .map { (frame, group) -> OtioMarker(frame, group.joinToString("; ") { it.name }) }
}

fun encodeOtioSegment(name: String): String {
    val out = StringBuilder()
    for (ch in name) {
        val ok = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~'
        if (ok) {
            out.append(ch)
        } else {
            for (b in ch.toString().encodeToByteArray()) {
                out.append('%')
                out.append("%02X".format(Locale.US, b.toInt() and 0xFF))
            }
        }
    }
    return out.toString()
}

/** Relative to the `.otio` folder. API 29+ mirrors Documents beside Movies. Earlier APIs sit together. */
fun otioMovieUrl(api29Plus: Boolean, fileName: String): String {
    val enc = encodeOtioSegment(fileName)
    return if (api29Plus) "../../Movies/Camera%20Cast/$enc" else enc
}

fun otioSyncUrl(fileName: String): String = encodeOtioSegment(fileName)

/**
 * Standard OTIO only. No GPS. Parts are clips, split pauses and lost spans are gaps,
 * and the sync WAV sits on its own audio track over the chirp (1 s of silence leads the WAV).
 * A temperature file, when present, is an extra reference for that thermal stretch.
 * Each extra microphone WAV is its own audio track for the span it recorded.
 * Movie parts stay the references whose timing ffprobe must match.
 */
fun buildOtio(
    name: String,
    parts: List<OtioPart>,
    syncFileName: String?,
    syncOffsetUs: Long,
    api29Plus: Boolean,
    takeStartOfDayUs: Long,
    temperatures: List<OtioTemperature> = emptyList(),
    mics: List<OtioMicFile> = emptyList(),
): String {
    val fps = parts.firstOrNull()?.frameRate?.coerceAtLeast(1) ?: 30
    val video = ArrayList<String>()
    val audio = ArrayList<String>()
    for (part in parts) {
        val rate = part.frameRate.coerceAtLeast(1)
        if (part.gapBeforeUs > 0L) {
            val gapFrames = usToFrames(part.gapBeforeUs, rate)
            val gap = gapJson(if (part.lost) "Lost" else "Pause", gapFrames, rate)
            video.add(gap)
            audio.add(gap)
            if (part.lost) {
                // The lost marker hangs on the following clip, at its first frame.
            }
        }
        val duration = usToFrames(part.durationUs, rate).coerceAtLeast(1L)
        val start = timecodeFrames(part.startOfDayUs, rate)
        val marks = ArrayList(part.markers)
        if (part.lost && part.gapBeforeUs > 0L) {
            val reason = part.lostReason?.ifBlank { null } ?: "interrupted"
            marks.add(OtioMarker(0, lostMarkerName(part.gapBeforeUs, reason)))
        }
        val markers = coalesceMarkers(marks).map { markerJson(it, start, rate) }
        val url = otioMovieUrl(api29Plus, part.fileName)
        val clip = clipJson(part.fileName, url, start, duration, start, duration, rate, markers)
        video.add(clip)
        audio.add(clip)
    }
    val tracks = ArrayList<String>()
    tracks.add(trackJson("Video", "Video", video))
    tracks.add(trackJson("Audio", "Audio", audio))
    if (syncFileName != null) {
        tracks.add(trackJson("Sync", "Audio", listOf(syncClip(syncFileName, syncOffsetUs, fps))))
    }
    if (temperatures.isNotEmpty()) {
        tracks.add(trackJson("Temperature", "Video", temperatureChildren(temperatures)))
    }
    for (mic in mics) {
        tracks.add(trackJson(mic.label, "Audio", listOf(micClip(mic))))
    }
    val global = rational(timecodeFrames(takeStartOfDayUs, fps), fps)
    return "{" +
        "\"OTIO_SCHEMA\":\"Timeline.1\"," +
        "\"metadata\":{}," +
        "\"name\":${jsonString(name)}," +
        "\"global_start_time\":$global," +
        "\"tracks\":{" +
        "\"OTIO_SCHEMA\":\"Stack.1\"," +
        "\"metadata\":{}," +
        "\"name\":\"tracks\"," +
        "\"source_range\":null," +
        "\"effects\":[]," +
        "\"markers\":[]," +
        "\"enabled\":true," +
        "\"children\":[${tracks.joinToString(",")}]" +
        "}}"
}

private fun temperatureChildren(spans: List<OtioTemperature>): List<String> {
    val out = ArrayList<String>()
    var cursorUs = 0L
    for (span in spans) {
        val rate = span.frameRate.coerceAtLeast(1)
        val start = span.startUs.coerceAtLeast(0L)
        val gapUs = (start - cursorUs).coerceAtLeast(0L)
        if (gapUs > 0L) out.add(gapJson("Pause", usToFrames(gapUs, rate), rate))
        val duration = span.frames.coerceAtLeast(1L)
        val available = span.availableFrames.coerceAtLeast(duration)
        out.add(
            clipJson(
                span.fileName,
                otioSyncUrl(span.fileName),
                span.sourceStart.coerceAtLeast(0L),
                duration,
                0,
                available,
                rate,
                emptyList(),
            ),
        )
        val spanUs = span.frames.coerceAtLeast(0L) * 1_000_000L / rate
        cursorUs = start + spanUs
    }
    return out
}

private fun micClip(mic: OtioMicFile): String {
    val samples = (mic.durationUs.coerceAtLeast(0L) * Chirp.SAMPLE_RATE / 1_000_000L).coerceAtLeast(1L)
    return clipJson(mic.fileName, otioSyncUrl(mic.fileName), 0, samples, 0, samples, Chirp.SAMPLE_RATE, emptyList())
}

private fun syncClip(fileName: String, syncOffsetUs: Long, fps: Int): String {
    val leadUs = 1_000_000L
    val wavUs = leadUs + chirpUs() + 3_000_000L
    val full = usToFrames(wavUs, fps).coerceAtLeast(1L)
    val offset = syncOffsetUs.coerceAtLeast(0L)
    val timelineStartUs = offset - leadUs
    val trimUs = if (timelineStartUs < 0L) -timelineStartUs else 0L
    val gapUs = if (timelineStartUs > 0L) timelineStartUs else 0L
    val sourceStart = usToFrames(trimUs, fps)
    val duration = (full - sourceStart).coerceAtLeast(1L)
    val clip = clipJson(fileName, otioSyncUrl(fileName), sourceStart, duration, 0, full, fps, emptyList())
    return if (gapUs > 0L) gapJson("Sync lead", usToFrames(gapUs, fps), fps) + "," + clip else clip
}

private fun chirpUs(): Long = (Chirp.markSamples() * 1_000_000L) / Chirp.SAMPLE_RATE

private fun usToFrames(us: Long, fps: Int): Long {
    val rate = fps.coerceAtLeast(1)
    return (us.coerceAtLeast(0L) * rate + 500_000L) / 1_000_000L
}

private fun trackJson(name: String, kind: String, children: List<String>): String {
    val flat = children.joinToString(",")
    return "{" +
        "\"OTIO_SCHEMA\":\"Track.1\"," +
        "\"metadata\":{}," +
        "\"name\":${jsonString(name)}," +
        "\"kind\":${jsonString(kind)}," +
        "\"source_range\":null," +
        "\"effects\":[]," +
        "\"markers\":[]," +
        "\"enabled\":true," +
        "\"children\":[$flat]" +
        "}"
}

private fun gapJson(name: String, frames: Long, fps: Int): String {
    val range = timeRange(0, frames.coerceAtLeast(1L), fps)
    return "{" +
        "\"OTIO_SCHEMA\":\"Gap.1\"," +
        "\"metadata\":{}," +
        "\"name\":${jsonString(name)}," +
        "\"source_range\":$range," +
        "\"effects\":[]," +
        "\"enabled\":true" +
        "}"
}

private fun clipJson(
    name: String,
    url: String,
    sourceStart: Long,
    sourceDuration: Long,
    availableStart: Long,
    availableDuration: Long,
    fps: Int,
    markers: List<String>,
): String {
    val source = timeRange(sourceStart, sourceDuration, fps)
    val available = timeRange(availableStart, availableDuration, fps)
    return "{" +
        "\"OTIO_SCHEMA\":\"Clip.1\"," +
        "\"metadata\":{}," +
        "\"name\":${jsonString(name)}," +
        "\"source_range\":$source," +
        "\"media_reference\":{" +
        "\"OTIO_SCHEMA\":\"ExternalReference.1\"," +
        "\"metadata\":{}," +
        "\"target_url\":${jsonString(url)}," +
        "\"available_range\":$available" +
        "}," +
        "\"effects\":[]," +
        "\"markers\":[${markers.joinToString(",")}]," +
        "\"enabled\":true" +
        "}"
}

private fun markerJson(marker: OtioMarker, sourceStart: Long, fps: Int): String {
    val range = timeRange(sourceStart + marker.frame, 1, fps)
    return "{" +
        "\"OTIO_SCHEMA\":\"Marker.1\"," +
        "\"metadata\":{}," +
        "\"name\":${jsonString(marker.name)}," +
        "\"color\":\"GREEN\"," +
        "\"marked_range\":$range" +
        "}"
}

private fun timeRange(start: Long, duration: Long, fps: Int): String =
    "{\"OTIO_SCHEMA\":\"TimeRange.1\",\"start_time\":${rational(start, fps)},\"duration\":${rational(duration, fps)}}"

private fun rational(value: Long, rate: Int): String =
    "{\"OTIO_SCHEMA\":\"RationalTime.1\",\"value\":$value,\"rate\":$rate}"

private fun jsonString(text: String): String {
    val out = StringBuilder("\"")
    for (ch in text) {
        when (ch) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (ch.code < 32) out.append("\\u%04x".format(Locale.US, ch.code)) else out.append(ch)
        }
    }
    out.append('"')
    return out.toString()
}
