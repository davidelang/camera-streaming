package com.davidlang.cameracast

import java.util.Locale

/** 0bda:5840 sends blank or noisy frames for the first 3.3 s. Other cameras only drop a blank picture. */
fun thermalWarmupMs(vendorId: Int, productId: Int): Long =
    if (vendorId == 0x0bda && productId == 0x5840) 3_300L else 0L

/** °C = raw / 64 − 273.15. A raw step of 4 is 0.0625 °C. */
fun celsius(raw: Int): Double = (raw and 0xffff) / 64.0 - 273.15

fun celsiusLabel(celsius: Double): String = String.format(Locale.US, "%.2f", celsius)

/**
 * Drops frames until [warmupMs] has passed, then drops leading frames whose picture half is blank.
 * A later blank frame is kept.
 */
class ThermalGate(private val warmupMs: Long) {
    private var origin = Long.MIN_VALUE
    private var seenPicture = false

    fun keep(nowMs: Long, blank: Boolean): Boolean {
        if (origin == Long.MIN_VALUE) origin = nowMs
        if (warmupMs > 0L && nowMs - origin < warmupMs) return false
        if (!seenPicture) {
            if (blank) return false
            seenPicture = true
        }
        return true
    }
}

/** Picture half of packed YUYV: the Y bytes are all 0. Width is the caller's, not a fixed camera. */
fun pictureHalfBlank(data: ByteArray, length: Int, width: Int, height: Int): Boolean {
    if (width < 2 || width % 2 != 0 || height < 2 || height % 2 != 0) return false
    val rows = height / 2
    val need = width * rows * 2
    if (length < need || data.size < need) return false
    val pairs = width / 2
    var src = 0
    for (y in 0 until rows) {
        for (pair in 0 until pairs) {
            if (src + 3 >= length) return false
            val y0 = data[src].toInt() and 0xff
            val y1 = data[src + 2].toInt() and 0xff
            if (y0 != 0 || y1 != 0) return false
            src += 4
        }
    }
    return true
}

/**
 * Bottom half of a packed frame. Each pixel is one little-endian sample, not chroma.
 * [width] is the mode's own width.
 */
fun temperatures(data: ByteArray, length: Int, width: Int, height: Int): ShortArray? {
    if (width < 1 || height < 2 || height % 2 != 0) return null
    val rows = height / 2
    val count = width * rows
    val offset = count * 2
    if (length < offset + count * 2 || data.size < offset + count * 2) return null
    val out = ShortArray(count)
    var src = offset
    for (i in 0 until count) {
        val lo = data[src].toInt() and 0xff
        val hi = data[src + 1].toInt() and 0xff
        out[i] = ((hi shl 8) or lo).toShort()
        src += 2
    }
    return out
}

fun sampleCelsius(samples: ShortArray, width: Int, x: Int, y: Int): Double {
    val raw = samples[y * width + x].toInt()
    return celsius(raw)
}

fun temperatureExtent(samples: ShortArray): Pair<Double, Double> {
    var min = Double.POSITIVE_INFINITY
    var max = Double.NEGATIVE_INFINITY
    for (sample in samples) {
        val value = celsius(sample.toInt())
        if (value < min) min = value
        if (value > max) max = value
    }
    return min to max
}

/** Uncompressed 16-bit greyscale, little-endian, one sample per pixel, frames concatenated. */
fun encodeTemperatures(frames: List<ShortArray>): ByteArray {
    var count = 0
    for (frame in frames) count += frame.size
    val out = ByteArray(count * 2)
    var index = 0
    for (frame in frames) {
        for (sample in frame) {
            val bits = sample.toInt() and 0xffff
            out[index++] = (bits and 0xff).toByte()
            out[index++] = ((bits ushr 8) and 0xff).toByte()
        }
    }
    return out
}

fun decodeTemperatures(bytes: ByteArray): ShortArray {
    val count = bytes.size / 2
    val out = ShortArray(count)
    var index = 0
    for (sample in 0 until count) {
        val lo = bytes[index].toInt() and 0xff
        val hi = bytes[index + 1].toInt() and 0xff
        out[sample] = ((hi shl 8) or lo).toShort()
        index += 2
    }
    return out
}

fun thermalBarWidth(pictureHeight: Int): Int {
    val fromHeight = pictureHeight / 2
    return fromHeight.coerceIn(72, 128)
}

/** Preferred size of the min and max labels, before they are fitted to the bar. */
fun thermalLabelTextSize(barWidth: Int): Float =
    (barWidth * 0.22f).coerceIn(12f, 28f)

/**
 * Shrink [preferred] so a label [measuredWidth] wide fits in [available].
 * Width scales with the size.
 */
fun fittedLabelTextSize(preferred: Float, measuredWidth: Float, available: Float): Float {
    if (measuredWidth <= available || measuredWidth <= 0f) return preferred
    return (preferred * available / measuredWidth).coerceIn(8f, preferred)
}

/**
 * Left edge of a min or max label. The preferred place is 32 px into the bar,
 * beside the scale. A label that would pass the bar's right edge shifts left.
 */
fun thermalLabelX(pictureWidth: Int, barWidth: Int, textWidth: Float): Float {
    val margin = 4f
    val preferred = pictureWidth + 32f
    val right = pictureWidth + barWidth - margin
    val leftLimit = pictureWidth + margin
    if (preferred + textWidth <= right) return preferred
    return (right - textWidth).coerceAtLeast(leftLimit)
}

/** Colourised picture plus the scale bar. The height is the picture half, not the tall frame. */
fun thermalOutputSize(modeWidth: Int, modeHeight: Int): FrameSize {
    val pictureHeight = modeHeight / 2
    return FrameSize(modeWidth + thermalBarWidth(pictureHeight), pictureHeight)
}

fun crosshairStart(pictureWidth: Int, pictureHeight: Int): Pair<Int, Int> =
    pictureWidth / 2 to pictureHeight / 2

/** [nx] and [ny] are 0..1 across the colourised frame, bar included. A tap on the bar is ignored. */
fun crosshairFromTap(
    nx: Float,
    ny: Float,
    pictureWidth: Int,
    imageWidth: Int,
    pictureHeight: Int,
): Pair<Int, Int>? {
    if (pictureWidth < 1 || pictureHeight < 1 || imageWidth < pictureWidth) return null
    if (nx < 0f || ny < 0f || nx > 1f || ny > 1f) return null
    val px = nx * imageWidth
    if (px >= pictureWidth) return null
    val x = px.toInt().coerceIn(0, pictureWidth - 1)
    val y = (ny * pictureHeight).toInt().coerceIn(0, pictureHeight - 1)
    return x to y
}

private val ironStops = arrayOf(
    0f to intArrayOf(0, 0, 0),
    0.15f to intArrayOf(20, 0, 90),
    0.30f to intArrayOf(120, 0, 140),
    0.45f to intArrayOf(200, 20, 20),
    0.60f to intArrayOf(255, 80, 0),
    0.75f to intArrayOf(255, 180, 0),
    0.90f to intArrayOf(255, 240, 80),
    1f to intArrayOf(255, 255, 255),
)

fun ironArgb(unit: Float): Int {
    val t = unit.coerceIn(0f, 1f)
    var upper = 1
    while (upper < ironStops.size && ironStops[upper].first < t) upper++
    if (upper >= ironStops.size) upper = ironStops.size - 1
    val lower = (upper - 1).coerceAtLeast(0)
    val left = ironStops[lower]
    val right = ironStops[upper]
    val span = (right.first - left.first).coerceAtLeast(0.0001f)
    val mix = if (upper == lower) 0f else ((t - left.first) / span).coerceIn(0f, 1f)
    fun channel(index: Int): Int {
        val value = left.second[index] + (right.second[index] - left.second[index]) * mix
        return value.toInt().coerceIn(0, 255)
    }
    return (0xff shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
}

data class ThermalImage(
    val pixels: IntArray,
    val width: Int,
    val height: Int,
    val pictureWidth: Int,
    val crossX: Int,
    val crossY: Int,
    val minC: Double,
    val maxC: Double,
    val crossC: Double,
)

/** Iron picture, a bar down the right, and a crosshair. Labels are drawn by the bitmap wrapper. */
fun composeThermal(
    samples: ShortArray,
    pictureWidth: Int,
    pictureHeight: Int,
    crossX: Int,
    crossY: Int,
): ThermalImage? {
    if (pictureWidth < 1 || pictureHeight < 1 || samples.size < pictureWidth * pictureHeight) return null
    var minRaw = 0xffff
    var maxRaw = 0
    val count = pictureWidth * pictureHeight
    for (i in 0 until count) {
        val raw = samples[i].toInt() and 0xffff
        if (raw < minRaw) minRaw = raw
        if (raw > maxRaw) maxRaw = raw
    }
    val span = (maxRaw - minRaw).coerceAtLeast(1)
    val bar = thermalBarWidth(pictureHeight)
    val outW = pictureWidth + bar
    val pixels = IntArray(outW * pictureHeight)
    val barColour = (0xff shl 24) or (0x10 shl 16) or (0x10 shl 8) or 0x10
    for (y in 0 until pictureHeight) {
        val dst = y * outW
        for (x in pictureWidth until outW) pixels[dst + x] = barColour
        for (x in 0 until pictureWidth) {
            val raw = samples[y * pictureWidth + x].toInt() and 0xffff
            val unit = (raw - minRaw).toFloat() / span
            pixels[dst + x] = ironArgb(unit)
        }
        val along = if (pictureHeight == 1) 1f else 1f - y.toFloat() / (pictureHeight - 1)
        val gradient = ironArgb(along)
        val gx0 = pictureWidth + 8
        val gx1 = (pictureWidth + 28).coerceAtMost(outW)
        for (x in gx0 until gx1) pixels[dst + x] = gradient
    }
    val cx = crossX.coerceIn(0, pictureWidth - 1)
    val cy = crossY.coerceIn(0, pictureHeight - 1)
    drawCrosshair(pixels, outW, pictureHeight, cx, cy)
    val crossRaw = samples[cy * pictureWidth + cx].toInt() and 0xffff
    return ThermalImage(
        pixels,
        outW,
        pictureHeight,
        pictureWidth,
        cx,
        cy,
        celsius(minRaw),
        celsius(maxRaw),
        celsius(crossRaw),
    )
}

fun drawCrosshair(pixels: IntArray, stride: Int, height: Int, x: Int, y: Int) {
    val arm = (minOf(stride, height) / 12).coerceAtLeast(6)
    val black = 0xff000000.toInt()
    val white = 0xffffffff.toInt()
    fun put(px: Int, py: Int, color: Int) {
        if (px < 0 || py < 0 || px >= stride || py >= height) return
        pixels[py * stride + px] = color
    }
    for (d in -arm..arm) {
        for (t in -1..1) {
            put(x + d, y + t, black)
            put(x + t, y + d, black)
        }
    }
    for (d in -arm..arm) {
        put(x + d, y, white)
        put(x, y + d, white)
    }
}
