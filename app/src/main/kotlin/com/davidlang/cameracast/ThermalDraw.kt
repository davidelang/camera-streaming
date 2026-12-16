package com.davidlang.cameracast

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** The colourised frame the phone, the recording, and the presentation share. */
fun thermalBitmap(image: ThermalImage): Bitmap {
    val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(image.pixels, 0, image.width, 0, 0, image.width, image.height)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val bar = thermalBarWidth(image.height)
    paint.textSize = (bar * 0.22f).coerceIn(12f, 28f)
    paint.textAlign = Paint.Align.LEFT
    fun drawLabel(text: String, x: Float, y: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = Color.BLACK
        canvas.drawText(text, x, y, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawText(text, x, y, paint)
    }
    val scaleX = (image.pictureWidth + 32).toFloat()
    drawLabel(celsiusLabel(image.maxC) + "°", scaleX, paint.textSize + 2f)
    drawLabel(celsiusLabel(image.minC) + "°", scaleX, (image.height - 6).toFloat())
    val reading = celsiusLabel(image.crossC) + "°"
    val readingW = paint.measureText(reading)
    var tx = image.crossX + 10f
    var ty = image.crossY - 8f
    if (ty < paint.textSize) ty = image.crossY + paint.textSize + 6f
    if (tx + readingW > image.pictureWidth - 2) tx = (image.crossX - readingW - 10f).coerceAtLeast(2f)
    drawLabel(reading, tx, ty)
    return bitmap
}
