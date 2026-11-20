package com.davidlang.cameracast

data class FrameSize(val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height.toLong()
}

/**
 * Highest supported size, or the highest that still fits inside [cap] when a cap is set.
 * A cap below every supported size keeps the smallest supported size.
 */
fun selectRecordingSize(supported: List<FrameSize>, cap: FrameSize?): FrameSize {
    require(supported.isNotEmpty())
    val pool = if (cap == null) {
        supported
    } else {
        val under = supported.filter { it.width <= cap.width && it.height <= cap.height }
        if (under.isNotEmpty()) under else listOf(supported.minBy { it.pixels })
    }
    return pool.maxWith(compareBy<FrameSize> { it.pixels }.thenBy { it.width })
}

/** Same picture shape, within a few percent. A 16:9 frame is not a 4:3 frame. */
fun sameShape(a: FrameSize, b: FrameSize): Boolean {
    if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return false
    val left = a.width.toLong() * b.height.toLong()
    val right = b.width.toLong() * a.height.toLong()
    val diff = kotlin.math.abs(left - right)
    val scale = maxOf(left, right)
    return diff * 100 <= scale * 3
}

/** [cap] may be the display's orientation. The recording size keeps its own. */
fun orientedLike(size: FrameSize, like: FrameSize): FrameSize {
    val sizeWide = size.width >= size.height
    val likeWide = like.width >= like.height
    return if (sizeWide == likeWide) size else FrameSize(size.height, size.width)
}

/**
 * Preview size for the recorded frame. [cap] may lower it and may not change its shape.
 * A null cap keeps the recording size, or the closest same-shape size the camera has.
 */
fun previewSizeForRecording(supported: List<FrameSize>, recording: FrameSize, cap: FrameSize?): FrameSize {
    require(supported.isNotEmpty())
    val shaped = supported.filter { sameShape(it, recording) }.ifEmpty { supported }
    val box = if (cap == null) null else orientedLike(cap, recording)
    val fitting = if (box == null) {
        shaped.filter { it.pixels <= recording.pixels }.ifEmpty { shaped }
    } else {
        val under = shaped.filter {
            it.width <= box.width && it.height <= box.height && it.pixels <= recording.pixels
        }
        if (under.isNotEmpty()) under else listOf(shaped.minBy { it.pixels })
    }
    return fitting.maxWith(compareBy<FrameSize> { it.pixels }.thenBy { it.width })
}

/** Target passed to the camera when a display cap is on. Same shape as [recording]. */
fun cappedRecordingBox(recording: FrameSize, cap: FrameSize?): FrameSize {
    if (cap == null || recording.width <= 0 || recording.height <= 0) return recording
    val box = orientedLike(cap, recording)
    if (recording.width <= box.width && recording.height <= box.height) return recording
    val scale = minOf(
        box.width.toDouble() / recording.width.toDouble(),
        box.height.toDouble() / recording.height.toDouble(),
    )
    val width = (recording.width * scale).toInt().coerceAtLeast(1)
    val height = (recording.height * scale).toInt().coerceAtLeast(1)
    return FrameSize(width, height)
}

/** Preferred preview sizes, best first. Other shapes stay as a last resort so a bind can succeed. */
fun orderPreviewSizes(supported: List<FrameSize>, recording: FrameSize, cap: FrameSize?): List<FrameSize> {
    if (supported.isEmpty()) return supported
    val best = previewSizeForRecording(supported, recording, cap)
    val rest = supported.filter { it != best }
    val same = rest.filter { sameShape(it, recording) }.sortedByDescending { it.pixels }
    val other = rest.filter { !sameShape(it, recording) }
    return listOf(best) + same + other
}
