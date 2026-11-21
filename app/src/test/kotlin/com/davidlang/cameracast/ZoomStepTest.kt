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
}
