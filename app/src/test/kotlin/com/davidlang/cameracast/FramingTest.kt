package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingTest {
    @Test
    fun fourByThreeOnSixteenByNineIsFullHeightTopRight() {
        val picture = framedPicture(1920, 1080, 4f / 3f, 104, landscape = true, fullScreen = false)
        assertEquals(0, picture.top)
        assertEquals(1080, picture.height())
        assertEquals(1920, picture.right)
        assertTrue(picture.left > 0)
        assertEquals(picture.width().toFloat() / picture.height(), 4f / 3f, 0.02f)
    }

    @Test
    fun sixteenByNineFillsASixteenByNineScreen() {
        val picture = framedPicture(1920, 1080, 16f / 9f, 104, landscape = true, fullScreen = true)
        assertEquals(0, picture.left)
        assertEquals(0, picture.top)
        assertEquals(1920, picture.right)
        assertEquals(1080, picture.bottom)
    }

    @Test
    fun fullScreenDoesNotCrop() {
        val picture = framedPicture(1920, 1080, 4f / 3f, 104, landscape = true, fullScreen = true)
        assertEquals(0, picture.top)
        assertEquals(1080, picture.height())
        assertEquals(1920, picture.right)
        assertTrue(picture.left > 0)
        assertTrue(picture.width() < 1920)
    }

    @Test
    fun narrowLeftoverShrinksAndStaysTopRight() {
        val picture = framedPicture(800, 600, 16f / 9f, 104, landscape = true, fullScreen = false)
        assertEquals(0, picture.top)
        assertEquals(800, picture.right)
        assertTrue(picture.left >= 104)
        assertTrue(picture.height() < 600)
    }

    @Test
    fun portraitStaysTopNotCentred() {
        val picture = framedPicture(1080, 2400, 9f / 16f, 104, landscape = false, fullScreen = false)
        assertEquals(0, picture.top)
        assertEquals(0, picture.left)
        assertEquals(1080, picture.width())
        assertTrue(picture.bottom < 2400)
    }
}
