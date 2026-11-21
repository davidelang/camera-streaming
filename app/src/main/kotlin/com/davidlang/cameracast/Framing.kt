package com.davidlang.cameracast

/**
 * The picture rectangle is the frame's own aspect. Top and right stay put.
 * It is fit to the full screen and is not shrunk to leave a column.
 * Nothing is clipped. Full screen uses the same rectangle.
 */
data class PictureRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun width(): Int = right - left
    fun height(): Int = bottom - top
}

fun framedPicture(fullW: Int, fullH: Int, aspect: Float): PictureRect {
    val safe = if (aspect > 0.05f) aspect else 1f
    val boundW = fullW.coerceAtLeast(1)
    val boundH = fullH.coerceAtLeast(1)
    var width = boundW
    var height = (width / safe).toInt().coerceAtLeast(1)
    if (height > boundH) {
        height = boundH
        width = (height * safe).toInt().coerceAtLeast(1)
    }
    if (width > boundW) width = boundW
    if (height > boundH) height = boundH
    val left = (fullW - width).coerceAtLeast(0)
    return PictureRect(left, 0, left + width, height.coerceAtMost(fullH))
}

/**
 * Stays open only when [picture] is already the full-screen fit and both sides of
 * the leftover band are at least [column]. Full screen starts hidden.
 */
fun controlsStayOpen(
    fullW: Int,
    fullH: Int,
    picture: PictureRect,
    column: Int,
    fullScreen: Boolean,
): Boolean {
    if (fullScreen || column <= 0) return false
    val landscape = fullW >= fullH
    val bandW = if (landscape) picture.left else fullW
    val bandH = if (landscape) fullH else (fullH - picture.bottom).coerceAtLeast(0)
    return bandW >= column && bandH >= column
}
