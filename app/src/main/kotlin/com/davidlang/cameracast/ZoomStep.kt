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
     * [arrayW] and [arrayH] are the active array, or the USB frame when there is no array.
     * [cropWidth] is CameraX linear zoom (crop width is 1/ratio). Camera2 leaves it false and stays logarithmic.
     * [linearRatio] is USB zoom: the ratio moves in a straight line from min to max.
     */
    fun onePixel(
        linear: Float,
        min: Float,
        max: Float,
        arrayW: Int,
        arrayH: Int,
        zoomIn: Boolean,
        cropWidth: Boolean = false,
        linearRatio: Boolean = false,
    ): Float {
        val current = linear.coerceIn(0f, 1f)
        if (max <= min || arrayW < 2 || arrayH < 2) return current
        val ratio = zoomRatio(current, min, max, cropWidth, linearRatio)
        var candidate = nearestPixelRatio(ratio, arrayW, arrayH, zoomIn)
        var guard = 0
        while (guard < 32) {
            if (zoomIn && candidate <= ratio) return current
            if (!zoomIn && candidate >= ratio) return current
            var nextLinear = linearFromZoom(candidate, min, max, cropWidth, linearRatio)
            if (zoomIn && nextLinear <= current) nextLinear = java.lang.Math.nextUp(current)
            if (!zoomIn && nextLinear >= current) nextLinear = java.lang.Math.nextDown(current)
            nextLinear = nextLinear.coerceIn(0f, 1f)
            val mapped = zoomRatio(nextLinear, min, max, cropWidth, linearRatio)
            if (nextLinear != current && cropChanged(ratio, mapped, arrayW, arrayH, zoomIn)) return nextLinear
            val further = if (zoomIn) java.lang.Math.nextUp(candidate) else java.lang.Math.nextDown(candidate)
            val stepped = nearestPixelRatio(further, arrayW, arrayH, zoomIn)
            if (stepped == candidate) return current
            candidate = stepped
            guard++
        }
        return current
    }

    /**
     * Next absolute zoom for a USB camera. The control is an integer, and a one-pixel
     * ratio from 1x is smaller than one unit, so truncating the ratio leaves the control put.
     * Walk one unit at a time until the frame crop changes, which is one pixel when the
     * control is finer than a pixel and the smallest move when one unit already covers more.
     */
    fun nextUsbControl(
        current: Int,
        zoomMin: Int,
        zoomMax: Int,
        frameW: Int,
        frameH: Int,
        zoomIn: Boolean,
    ): Int {
        if (zoomMax <= zoomMin || zoomMin <= 0 || frameW < 2 || frameH < 2) return current
        var value = current.coerceIn(zoomMin, zoomMax)
        val startW = usbZoomCrop(frameW, value, zoomMin)
        val startH = usbZoomCrop(frameH, value, zoomMin)
        while (true) {
            if (zoomIn && value >= zoomMax) return value
            if (!zoomIn && value <= zoomMin) return value
            val next = if (zoomIn) value + 1 else value - 1
            val width = usbZoomCrop(frameW, next, zoomMin)
            val height = usbZoomCrop(frameH, next, zoomMin)
            val changed = if (zoomIn) width < startW || height < startH else width > startW || height > startH
            value = next
            if (changed) return value
        }
    }
}

private fun zoomRatio(linear: Float, min: Float, max: Float, cropWidth: Boolean, linearRatio: Boolean): Float {
    if (linearRatio) return ratioFromLinearSpan(linear, min, max)
    return if (cropWidth) ratioFromCropLinear(linear, min, max) else ratioFromLinear(linear, min, max)
}

private fun linearFromZoom(ratio: Float, min: Float, max: Float, cropWidth: Boolean, linearRatio: Boolean): Float {
    if (linearRatio) return linearSpanFromRatio(ratio, min, max)
    return if (cropWidth) cropLinearFromRatio(ratio, min, max) else linearFromRatio(ratio, min, max)
}

/** USB zoom. 0 is the minimum ratio and 1 is the maximum, on a straight line. */
internal fun ratioFromLinearSpan(linear: Float, min: Float, max: Float): Float {
    if (max <= min) return min
    return (min + (max - min) * linear.coerceIn(0f, 1f)).coerceIn(min, max)
}

/** Inverse of [ratioFromLinearSpan]. */
internal fun linearSpanFromRatio(ratio: Float, min: Float, max: Float): Float {
    if (max <= min || ratio <= min) return 0f
    if (ratio >= max) return 1f
    return ((ratio - min) / (max - min)).coerceIn(0f, 1f)
}

/** CameraX 1.6 linear zoom. 0 is the minimum ratio, 1 is the maximum, and crop width is 1/ratio. */
internal fun ratioFromCropLinear(linear: Float, min: Float, max: Float): Float {
    if (max <= min) return min
    if (linear >= 1f) return max
    if (linear <= 0f) return min
    val minCrop = 1.0 / min.toDouble()
    val maxCrop = 1.0 / max.toDouble()
    val crop = minCrop + (maxCrop - minCrop) * linear.toDouble()
    if (crop <= 0.0) return max
    return (1.0 / crop).toFloat().coerceIn(min, max)
}

/** Inverse of [ratioFromCropLinear]. The value CameraX setLinearZoom applies for [ratio]. */
internal fun cropLinearFromRatio(ratio: Float, min: Float, max: Float): Float {
    if (max <= min || ratio <= min) return 0f
    if (ratio >= max) return 1f
    val minCrop = 1.0 / min.toDouble()
    val maxCrop = 1.0 / max.toDouble()
    val span = maxCrop - minCrop
    if (span == 0.0) return 0f
    val crop = 1.0 / ratio.toDouble()
    return ((crop - minCrop) / span).toFloat().coerceIn(0f, 1f)
}

/** Crop of [side] at absolute zoom [zoom], where [zoomMin] is 1x. */
internal fun usbZoomCrop(side: Int, zoom: Int, zoomMin: Int): Int {
    if (side < 1 || zoom <= 0 || zoomMin <= 0) return 1
    return (side.toLong() * zoomMin.toLong() / zoom.toLong()).toInt().coerceIn(1, side)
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
