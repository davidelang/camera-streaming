package com.davidlang.cameracast

/** Linear zoom runs from 0 at the camera's minimum to 1 at its maximum. */
object ZoomStep {
    fun next(current: Float, delta: Float): Float = (current + delta).coerceIn(0f, 1f)

    /** One sixth of the way from minimum to maximum. Six presses from 0 reach 1. */
    fun sixth(current: Float, zoomIn: Boolean): Float {
        val next = current.toDouble() + if (zoomIn) 1.0 / 6.0 else -1.0 / 6.0
        val snapped = when {
            next >= 1.0 - 1e-5 -> 1.0
            next <= 1e-5 -> 0.0
            else -> next
        }
        return snapped.toFloat()
    }

    /**
     * The smallest linear move that changes the crop by one pixel.
     * [arrayW] and [arrayH] are the active array.
     */
    fun onePixel(
        linear: Float,
        min: Float,
        max: Float,
        arrayW: Int,
        arrayH: Int,
        zoomIn: Boolean,
    ): Float {
        val current = linear.coerceIn(0f, 1f)
        if (max <= min || arrayW < 2 || arrayH < 2) return current
        val ratio = ratioFromLinear(current, min, max)
        var candidate = nearestPixelRatio(ratio, arrayW, arrayH, zoomIn)
        var guard = 0
        while (guard < 32) {
            if (zoomIn && candidate <= ratio) return current
            if (!zoomIn && candidate >= ratio) return current
            var nextLinear = linearFromRatio(candidate, min, max)
            if (zoomIn && nextLinear <= current) nextLinear = java.lang.Math.nextUp(current)
            if (!zoomIn && nextLinear >= current) nextLinear = java.lang.Math.nextDown(current)
            nextLinear = nextLinear.coerceIn(0f, 1f)
            val mapped = ratioFromLinear(nextLinear, min, max)
            if (nextLinear != current && cropChanged(ratio, mapped, arrayW, arrayH, zoomIn)) return nextLinear
            val further = if (zoomIn) java.lang.Math.nextUp(candidate) else java.lang.Math.nextDown(candidate)
            val stepped = nearestPixelRatio(further, arrayW, arrayH, zoomIn)
            if (stepped == candidate) return current
            candidate = stepped
            guard++
        }
        return current
    }
}

internal fun cropSide(side: Int, ratio: Float): Int {
    if (side < 1) return 1
    return (side / ratio.coerceAtLeast(1e-4f)).toInt().coerceIn(1, side)
}

internal fun nearestPixelRatio(ratio: Float, arrayW: Int, arrayH: Int, zoomIn: Boolean): Float {
    val options = ArrayList<Float>(2)
    val wide = pixelRatio(ratio, arrayW, zoomIn)
    val tall = pixelRatio(ratio, arrayH, zoomIn)
    if (zoomIn) {
        if (wide > ratio) options.add(wide)
        if (tall > ratio) options.add(tall)
        if (options.isEmpty()) return ratio
        return options.min()
    }
    if (wide < ratio) options.add(wide)
    if (tall < ratio) options.add(tall)
    if (options.isEmpty()) return ratio
    return options.max()
}

private fun pixelRatio(ratio: Float, side: Int, zoomIn: Boolean): Float {
    val safe = ratio.coerceAtLeast(1e-4f)
    if (side < 2) return safe
    val crop = cropSide(side, safe)
    if (zoomIn) {
        if (crop <= 1) return safe
        val boundary = side.toDouble() / crop.toDouble()
        var next = java.lang.Math.nextUp(boundary.toFloat())
        if (next <= safe) next = java.lang.Math.nextUp(safe)
        var guard = 0
        while (cropSide(side, next) >= crop && guard < 24) {
            next = java.lang.Math.nextUp(next)
            guard++
        }
        return next
    }
    if (crop >= side) return safe
    val boundary = side.toDouble() / (crop + 1).toDouble()
    var next = boundary.toFloat()
    if (next >= safe) next = java.lang.Math.nextDown(safe)
    var guard = 0
    while (next > 0f && cropSide(side, next) <= crop && guard < 24) {
        next = java.lang.Math.nextDown(next)
        guard++
    }
    return next.coerceAtLeast(1e-4f)
}

private fun cropChanged(from: Float, to: Float, arrayW: Int, arrayH: Int, zoomIn: Boolean): Boolean {
    val beforeW = cropSide(arrayW, from)
    val beforeH = cropSide(arrayH, from)
    val afterW = cropSide(arrayW, to)
    val afterH = cropSide(arrayH, to)
    return if (zoomIn) afterW < beforeW || afterH < beforeH else afterW > beforeW || afterH > beforeH
}
