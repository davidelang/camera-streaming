package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomStepTest {
    @Test
    fun stepsAndClampsLinearZoom() {
        assertEquals(0.52f, ZoomStep.next(0.50f, 0.02f), 0.0001f)
        assertEquals(1f, ZoomStep.next(0.99f, 0.02f), 0f)
        assertEquals(0f, ZoomStep.next(0.01f, -0.02f), 0f)
    }

    @Test
    fun sixSixthsReachTheEnds() {
        var up = 0f
        repeat(6) { up = ZoomStep.sixth(up, zoomIn = true) }
        assertEquals(1f, up, 0f)
        var down = 1f
        repeat(6) { down = ZoomStep.sixth(down, zoomIn = false) }
        assertEquals(0f, down, 0f)
    }

    @Test
    fun onePixelChangesTheCropByOne() {
        val ratio = 2f
        val next = nearestPixelRatio(ratio, 4000, 3000, zoomIn = true)
        assertTrue(next > ratio)
        val beforeW = cropSide(4000, ratio)
        val beforeH = cropSide(3000, ratio)
        val afterW = cropSide(4000, next)
        val afterH = cropSide(3000, next)
        assertTrue(beforeW - afterW == 1 || beforeH - afterH == 1)
        assertTrue(beforeW - afterW <= 1 && beforeH - afterH <= 1)
        val linear = ZoomStep.onePixel(0.5f, 1f, 8f, 4000, 3000, zoomIn = true)
        assertTrue(linear > 0.5f)
        assertTrue(linear < 1f)
    }

    @Test
    fun cameraXLinearIsCropWidth() {
        assertEquals(1f, ratioFromCropLinear(0f, 1f, 8f), 0f)
        assertEquals(8f, ratioFromCropLinear(1f, 1f, 8f), 0f)
        val saved = 2f
        val restored = cropLinearFromRatio(saved, 1f, 8f)
        assertEquals(saved, ratioFromCropLinear(restored, 1f, 8f), 0.0001f)
        val beforeW = cropSide(4000, saved)
        val beforeH = cropSide(3000, saved)
        val stepped = ZoomStep.onePixel(restored, 1f, 8f, 4000, 3000, zoomIn = true, cropWidth = true)
        val ratio = ratioFromCropLinear(stepped, 1f, 8f)
        val afterW = cropSide(4000, ratio)
        val afterH = cropSide(3000, ratio)
        assertTrue(beforeW - afterW == 1 || beforeH - afterH == 1)
        assertTrue(beforeW - afterW <= 1 && beforeH - afterH <= 1)
        val out = ZoomStep.onePixel(stepped, 1f, 8f, 4000, 3000, zoomIn = false, cropWidth = true)
        val backW = cropSide(4000, ratioFromCropLinear(out, 1f, 8f))
        val backH = cropSide(3000, ratioFromCropLinear(out, 1f, 8f))
        assertTrue(backW - afterW == 1 || backH - afterH == 1)
        assertTrue(backW - afterW <= 1 && backH - afterH <= 1)
    }

    @Test
    fun usbLinearRatioStepsOneFramePixel() {
        val linear = 0.4f
        val min = 1f
        val max = 5f
        val ratio = ratioFromLinearSpan(linear, min, max)
        val beforeW = cropSide(1920, ratio)
        val beforeH = cropSide(1080, ratio)
        val stepped = ZoomStep.onePixel(linear, min, max, 1920, 1080, zoomIn = true, linearRatio = true)
        val next = ratioFromLinearSpan(stepped, min, max)
        val afterW = cropSide(1920, next)
        val afterH = cropSide(1080, next)
        assertTrue(stepped > linear)
        assertTrue(beforeW - afterW == 1 || beforeH - afterH == 1)
        assertTrue(beforeW - afterW <= 1 && beforeH - afterH <= 1)
        assertEquals(linear, linearSpanFromRatio(ratio, min, max), 0.0001f)
        val stayed = ZoomStep.onePixel(linear, 1f, 1f, 1920, 1080, zoomIn = true, linearRatio = true)
        assertEquals(linear, stayed, 0f)
    }

    @Test
    fun usbIntegerControlMovesOnTheFirstOnePixelPress() {
        val zoomMin = 100
        val zoomMax = 500
        val asked = ZoomStep.onePixel(
            0f,
            1f,
            zoomMax.toFloat() / zoomMin,
            1920,
            1080,
            zoomIn = true,
            linearRatio = true,
        )
        val truncated = zoomMin + ((zoomMax - zoomMin) * asked).toInt()
        assertEquals(zoomMin, truncated)
        val stepped = ZoomStep.nextUsbControl(zoomMin, zoomMin, zoomMax, 1920, 1080, zoomIn = true)
        assertEquals(zoomMin + 1, stepped)
        assertTrue(usbZoomCrop(1920, zoomMin, zoomMin) > usbZoomCrop(1920, stepped, zoomMin))
        assertEquals(zoomMin, ZoomStep.nextUsbControl(zoomMin, zoomMin, zoomMax, 1920, 1080, zoomIn = false))
        assertEquals(zoomMax, ZoomStep.nextUsbControl(zoomMax, zoomMin, zoomMax, 1920, 1080, zoomIn = true))
    }

    @Test
    fun usbIntegerControlSkipsUnitsThatDoNotChangeTheCrop() {
        val zoomMin = 100
        val current = 150
        val before = usbZoomCrop(100, current, zoomMin)
        val stepped = ZoomStep.nextUsbControl(current, zoomMin, 500, 100, 100, zoomIn = true)
        assertTrue(stepped > current + 1)
        assertEquals(before, usbZoomCrop(100, stepped - 1, zoomMin))
        assertEquals(before - 1, usbZoomCrop(100, stepped, zoomMin))
        val back = ZoomStep.nextUsbControl(stepped, zoomMin, 500, 100, 100, zoomIn = false)
        assertTrue(usbZoomCrop(100, back, zoomMin) > usbZoomCrop(100, stepped, zoomMin))
    }
}
