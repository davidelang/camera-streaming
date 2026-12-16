package com.davidlang.cameracast

import android.graphics.Bitmap
import android.graphics.BitmapFactory

fun decodeUsbBitmap(mode: UsbMode, kind: Int, data: ByteArray, length: Int): Bitmap? {
    if (length <= 0) return null
    val pixel = if (kind == USB_PIXEL_YUYV) UsbPixel.Yuyv else mode.pixel
    return if (pixel == UsbPixel.Yuyv) yuyvBitmap(data, length, mode.width, mode.height) else jpegBitmap(data, length)
}

private fun jpegBitmap(data: ByteArray, length: Int): Bitmap? {
    return try {
        BitmapFactory.decodeByteArray(data, 0, length)
    } catch (_: Exception) {
        null
    }
}

private fun yuyvBitmap(data: ByteArray, length: Int, width: Int, height: Int): Bitmap? {
    if (width < 2 || height < 2 || length < width * height * 2) return null
    val pixels = IntArray(width * height)
    var src = 0
    var dst = 0
    val rows = height
    val pairs = width / 2
    for (y in 0 until rows) {
        for (pair in 0 until pairs) {
            if (src + 3 >= length) break
            val y0 = data[src].toInt() and 0xff
            val u = data[src + 1].toInt() and 0xff
            val y1 = data[src + 2].toInt() and 0xff
            val v = data[src + 3].toInt() and 0xff
            src += 4
            pixels[dst++] = yuvToArgb(y0, u, v)
            pixels[dst++] = yuvToArgb(y1, u, v)
        }
    }
    return try {
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    } catch (_: Exception) {
        null
    }
}

private fun yuvToArgb(y: Int, u: Int, v: Int): Int {
    val c = y - 16
    val d = u - 128
    val e = v - 128
    val r = (298 * c + 409 * e + 128) shr 8
    val g = (298 * c - 100 * d - 208 * e + 128) shr 8
    val b = (298 * c + 516 * d + 128) shr 8
    return (0xff shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
}
