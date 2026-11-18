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
