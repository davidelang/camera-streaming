package com.davidlang.cameracast

/**
 * The picture rectangle is the frame's own aspect. Top and right stay put.
 * The rectangle grows until the left or bottom edge. Nothing is clipped.
 * Full screen only changes the usable edges. It does not crop.
 * When full screen is off, a band thinner than [column] shrinks the picture
 * just enough to leave that band, still anchored top-right.
 */
data class PictureRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun width(): Int = right - left
    fun height(): Int = bottom - top
}

fun framedPicture(
    fullW: Int,
    fullH: Int,
    aspect: Float,
    column: Int,
    landscape: Boolean,
    fullScreen: Boolean,
): PictureRect {
    val safe = if (aspect > 0.05f) aspect else 1f
    fun fit(maxW: Int, maxH: Int): Pair<Int, Int> {
        val boundW = maxW.coerceAtLeast(1)
        val boundH = maxH.coerceAtLeast(1)
        var width = boundW
        var height = (width / safe).toInt().coerceAtLeast(1)
        if (height > boundH) {
            height = boundH
            width = (height * safe).toInt().coerceAtLeast(1)
        }
        if (width > boundW) width = boundW
        if (height > boundH) height = boundH
        return width to height
    }
    val (width, height) = if (fullScreen) {
        fit(fullW, fullH)
    } else if (landscape) {
        val first = fit(fullW, fullH)
        if (fullW - first.first < column) fit((fullW - column).coerceAtLeast(1), fullH) else first
    } else {
        val first = fit(fullW, fullH)
        if (fullH - first.second < column) fit(fullW, (fullH - column).coerceAtLeast(1)) else first
    }
    val left = (fullW - width).coerceAtLeast(0)
    return PictureRect(left, 0, left + width, height.coerceAtMost(fullH))
}
