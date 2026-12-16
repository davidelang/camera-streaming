package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingTest {
    @Test
    fun fourByThreeOnSixteenByNineIsFullHeightTopRight() {
        val picture = framedPicture(1920, 1080, 4f / 3f)
        assertEquals(0, picture.top)
        assertEquals(1080, picture.height())
        assertEquals(1920, picture.right)
        assertTrue(picture.left >= 104)
        assertEquals(picture.width().toFloat() / picture.height(), 4f / 3f, 0.02f)
        assertTrue(controlsStayOpen(1920, 1080, picture, 104, fullScreen = false))
    }

    @Test
    fun sixteenByNineFillsASixteenByNineScreenAndDoesNotPin() {
        val picture = framedPicture(1920, 1080, 16f / 9f)
        assertEquals(0, picture.left)
        assertEquals(0, picture.top)
        assertEquals(1920, picture.right)
        assertEquals(1080, picture.bottom)
        assertFalse(controlsStayOpen(1920, 1080, picture, 104, fullScreen = false))
        assertFalse(controlsStayOpen(1920, 1080, picture, 104, fullScreen = true))
    }

    @Test
    fun fullScreenDoesNotCrop() {
        val picture = framedPicture(1920, 1080, 4f / 3f)
        assertEquals(0, picture.top)
        assertEquals(1080, picture.height())
        assertEquals(1920, picture.right)
        assertTrue(picture.left > 0)
        assertTrue(picture.width() < 1920)
    }

    @Test
    fun thinLeftoverDoesNotShrinkThePicture() {
        val picture = framedPicture(800, 600, 16f / 9f)
        assertEquals(0, picture.top)
        assertEquals(0, picture.left)
        assertEquals(800, picture.right)
        assertTrue(picture.height() < 600)
        assertTrue(600 - picture.bottom < 104 || picture.left < 104)
        assertFalse(controlsStayOpen(800, 600, picture, 104, fullScreen = false))
    }

    @Test
    fun portraitStaysTopNotCentred() {
        val picture = framedPicture(1080, 2400, 9f / 16f)
        assertEquals(0, picture.top)
        assertEquals(0, picture.left)
        assertEquals(1080, picture.width())
        assertTrue(picture.bottom < 2400)
        assertTrue(controlsStayOpen(1080, 2400, picture, 104, fullScreen = false))
    }

    @Test
    fun wideLeftoverStaysTopRightAtTheLargestFit() {
        val fullW = 2400
        val fullH = 1080
        val picture = framedPicture(fullW, fullH, 4f / 3f)
        assertEquals(0, picture.top)
        assertEquals(fullW, picture.right)
        assertEquals(fullH, picture.height())
        assertEquals(4f / 3f, picture.width().toFloat() / picture.height(), 0.02f)
        assertTrue(picture.left > 104 * 2)
        assertTrue(controlsStayOpen(fullW, fullH, picture, 104, fullScreen = false))
    }
}
