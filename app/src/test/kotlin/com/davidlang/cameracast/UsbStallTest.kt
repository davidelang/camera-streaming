package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UsbStallTest {
    @Test
    fun noFrameByTheStartTimeout() {
        val started = 1_000L
        assertEquals(
            UsbStallDecision.None,
            usbStallDecision(started + 4_000L, started, 0L, 0L, 0L),
        )
        assertEquals(
            UsbStallDecision.NoFrame,
            usbStallDecision(started + 4_001L, started, 0L, 0L, 0L),
        )
    }

    @Test
    fun rawFramesWithNoneDecoded() {
        val started = 1_000L
        val now = started + 3_000L
        assertEquals(
            UsbStallDecision.None,
            usbStallDecision(now, started, 0L, now, 0L),
        )
        val late = started + 4_001L
        assertEquals(
            UsbStallDecision.Undecoded,
            usbStallDecision(late, started, 0L, late, 0L),
        )
    }

    @Test
    fun decodedFramesStoppingWhileRawFramesContinue() {
        assertEquals(
            UsbStallDecision.DecodedStopped,
            usbStallDecision(
                nowMs = 10_000L,
                streamStartedMs = 1_000L,
                warmupMs = 0L,
                rawFrameMs = 10_000L,
                decodedFrameMs = 7_000L,
            ),
        )
    }

    @Test
    fun healthyDecodedStream() {
        assertEquals(
            UsbStallDecision.None,
            usbStallDecision(
                nowMs = 10_000L,
                streamStartedMs = 1_000L,
                warmupMs = 0L,
                rawFrameMs = 10_000L,
                decodedFrameMs = 9_500L,
            ),
        )
    }

    @Test
    fun thermalWarmupIsNotAStall() {
        val started = 1_000L
        val frame = started + 100L
        val gate = ThermalGate(3_300L)
        assertFalse(gate.keep(frame, blank = true))
        val during = frame + 3_000L
        assertFalse(gate.keep(during, blank = true))
        assertEquals(
            UsbStallDecision.None,
            usbStallDecision(
                nowMs = during,
                streamStartedMs = started,
                warmupMs = 3_300L,
                rawFrameMs = during,
                decodedFrameMs = during,
            ),
        )
        assertEquals(
            UsbStallDecision.None,
            usbStallDecision(started + 4_000L, started, 3_300L, 0L, 0L),
        )
        assertEquals(
            UsbStallDecision.NoFrame,
            usbStallDecision(started + 3_300L + 4_001L, started, 3_300L, 0L, 0L),
        )
    }

    @Test
    fun truncatedMjpegAndShortYuyvReturnNoPicture() {
        val mjpeg = UsbMode(UsbPixel.Mjpeg, 640, 480, 30)
        val broken = byteArrayOf(0x00, 0x01, 0x02)
        assertNull(decodeUsbBitmap(mjpeg, USB_PIXEL_MJPEG, broken, broken.size))
        val yuyv = UsbMode(UsbPixel.Yuyv, 640, 480, 30)
        val short = ByteArray(8)
        assertNull(decodeUsbBitmap(yuyv, USB_PIXEL_YUYV, short, short.size))
    }

    @Test
    fun goneDeviceLeavesAndAConnectedOneDoesNot() {
        assertEquals(UsbLeaveKind.Removed, usbLeaveKind(stillConnected = false))
        assertEquals(UsbLeaveKind.PictureStopped, usbLeaveKind(stillConnected = true))
        assertEquals(UsbRecovery.Leave, usbRecoveryStep(UsbStallDecision.NoFrame, stillConnected = false, reopenTries = 0))
        assertEquals(UsbRecovery.Reopen, usbRecoveryStep(UsbStallDecision.Undecoded, stillConnected = true, reopenTries = 0))
        assertEquals(UsbRecovery.Reopen, usbRecoveryStep(UsbStallDecision.DecodedStopped, stillConnected = true, reopenTries = 1))
        assertEquals(UsbRecovery.Leave, usbRecoveryStep(UsbStallDecision.NoFrame, stillConnected = true, reopenTries = 2))
        assertEquals(UsbRecovery.Stay, usbRecoveryStep(UsbStallDecision.None, stillConnected = false, reopenTries = 2))
    }
}
