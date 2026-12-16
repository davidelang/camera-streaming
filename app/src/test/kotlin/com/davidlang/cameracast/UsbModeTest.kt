package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbModeTest {
    private val stick = listOf(
        UsbMode(UsbPixel.Mjpeg, 1920, 1080, 30),
        UsbMode(UsbPixel.Mjpeg, 1920, 1080, 15),
        UsbMode(UsbPixel.Mjpeg, 1280, 720, 30),
        UsbMode(UsbPixel.Mjpeg, 640, 480, 30),
        UsbMode(UsbPixel.Yuyv, 1920, 1080, 5),
        UsbMode(UsbPixel.Yuyv, 640, 480, 30),
        UsbMode(UsbPixel.Yuyv, 256, 192, 25),
        UsbMode(UsbPixel.Yuyv, 256, 384, 25),
    )

    @Test
    fun captureStickPicks1080p30WhenTheCapAllows() {
        assertEquals(
            UsbMode(UsbPixel.Mjpeg, 1920, 1080, 30),
            chooseUsbMode(stick, FrameSize(1920, 1080)),
        )
        assertEquals(
            UsbMode(UsbPixel.Mjpeg, 1920, 1080, 30),
            chooseUsbMode(stick, null),
        )
    }

    @Test
    fun captureStickPicksTheSmallerMjpegUnderALowCap() {
        assertEquals(
            UsbMode(UsbPixel.Mjpeg, 1280, 720, 30),
            chooseUsbMode(stick, FrameSize(1280, 720)),
        )
    }

    @Test
    fun doubleHeightYuyvIsNotChosen() {
        val pair = listOf(
            UsbMode(UsbPixel.Yuyv, 256, 192, 25),
            UsbMode(UsbPixel.Yuyv, 256, 384, 25),
        )
        assertEquals(UsbMode(UsbPixel.Yuyv, 256, 192, 25), chooseUsbMode(pair, null))
        assertEquals(
            UsbMode(UsbPixel.Yuyv, 1920, 1080, 5),
            chooseUsbMode(stick.filter { it.pixel == UsbPixel.Yuyv }, null),
        )
        assertNull(chooseUsbMode(emptyList(), null))
    }
}
