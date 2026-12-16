package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalFrameTest {
    /** Same list as UsbModeTest, including the YUYV 256×192 and 256×384 pair. */
    private val captureStick = listOf(
        UsbMode(UsbPixel.Mjpeg, 1920, 1080, 30),
        UsbMode(UsbPixel.Mjpeg, 1920, 1080, 15),
        UsbMode(UsbPixel.Mjpeg, 1280, 720, 30),
        UsbMode(UsbPixel.Mjpeg, 640, 480, 30),
        UsbMode(UsbPixel.Yuyv, 1920, 1080, 5),
        UsbMode(UsbPixel.Yuyv, 640, 480, 30),
        UsbMode(UsbPixel.Yuyv, 256, 192, 25),
        UsbMode(UsbPixel.Yuyv, 256, 384, 25),
    )

    /** 0bda:5840's pair: picture 256x192 under a 256x384 tall mode. */
    private val doubledHeight = listOf(
        UsbMode(UsbPixel.Yuyv, 256, 192, 25),
        UsbMode(UsbPixel.Yuyv, 256, 384, 25),
    )

    @Test
    fun fixtureTemperaturesAtItsRealSize() {
        val frame = load("thermal/seq_A384_0475.raw")
        val width = 256
        val height = 384
        assertEquals(width * height * 2, frame.size)
        val samples = temperatures(frame, frame.size, width, height)!!
        val (minC, maxC) = temperatureExtent(samples)
        assertEquals(19.10, minC, 0.01)
        assertEquals(30.79, maxC, 0.01)
        assertEquals(26.48, sampleCelsius(samples, width, 128, 96), 0.01)
        assertFalse(pictureHalfBlank(frame, frame.size, width, height))
    }

    @Test
    fun byteOrderAndStepUseTheGivenWidth() {
        val width = 12
        val height = 4
        val rows = height / 2
        val raw = ByteArray(width * height * 2)
        val value = 19176
        val x = 3
        val y = 1
        val at = (rows * width + y * width + x) * 2
        raw[at] = (value and 0xff).toByte()
        raw[at + 1] = ((value ushr 8) and 0xff).toByte()
        val samples = temperatures(raw, raw.size, width, height)!!
        val found = sampleCelsius(samples, width, x, y)
        assertEquals(celsius(value), found, 0.0001)
        assertEquals(0.0625, celsius(value + 4) - celsius(value), 0.0001)
        val swapped = ((value and 0xff) shl 8) or (value ushr 8)
        assertTrue(kotlin.math.abs(celsius(swapped) - found) > 1.0)
        val blank = ByteArray(width * height * 2)
        assertTrue(pictureHalfBlank(blank, blank.size, width, height))
    }

    @Test
    fun doubledHeightIsThermalAndTheCaptureStickIsNot() {
        val tall = UsbMode(UsbPixel.Yuyv, 256, 384, 25)
        assertTrue(isThermalModes(doubledHeight))
        assertEquals(tall, thermalTallMode(doubledHeight))
        assertEquals(tall, usbOpenMode(doubledHeight, FrameSize(1280, 720)))
        assertTrue(captureStick.contains(UsbMode(UsbPixel.Yuyv, 256, 192, 25)))
        assertTrue(captureStick.contains(UsbMode(UsbPixel.Yuyv, 256, 384, 25)))
        assertFalse(isThermalModes(captureStick))
        assertNull(thermalTallMode(captureStick))
        assertEquals(UsbMode(UsbPixel.Mjpeg, 1920, 1080, 30), usbOpenMode(captureStick, null))
        assertEquals(UsbMode(UsbPixel.Mjpeg, 1920, 1080, 30), usbOpenMode(captureStick, FrameSize(1920, 1080)))
        assertEquals(3_300L, thermalWarmupMs(0x0bda, 0x5840))
        assertEquals(0L, thermalWarmupMs(0x046d, 0x0825))
    }

    @Test
    fun leadingBlankAndWarmupFramesAreDropped() {
        val warmup = ThermalGate(3_300L)
        assertFalse(warmup.keep(1_000L, blank = false))
        assertFalse(warmup.keep(4_299L, blank = false))
        assertFalse(warmup.keep(4_300L, blank = true))
        assertTrue(warmup.keep(4_300L, blank = false))
        assertTrue(warmup.keep(8_000L, blank = true))
        val leading = ThermalGate(0L)
        assertFalse(leading.keep(0L, blank = true))
        assertTrue(leading.keep(1L, blank = false))
        assertTrue(leading.keep(2L, blank = true))
    }

    @Test
    fun rawFileRoundTripsBitForBit() {
        val frame = load("thermal/seq_A384_0475.raw")
        val width = 256
        val height = 384
        val samples = temperatures(frame, frame.size, width, height)!!
        val encoded = encodeTemperatures(listOf(samples))
        val bottom = frame.copyOfRange(width * (height / 2) * 2, frame.size)
        assertTrue(encoded.contentEquals(bottom))
        assertTrue(decodeTemperatures(encoded).contentEquals(samples))
        val again = encodeTemperatures(listOf(samples, samples))
        assertEquals(encoded.size * 2, again.size)
        assertTrue(again.copyOfRange(0, encoded.size).contentEquals(encoded))
        assertTrue(again.copyOfRange(encoded.size, again.size).contentEquals(encoded))
    }

    @Test
    fun crosshairStartsAtTheCentreAndATapMovesIt() {
        assertEquals(128 to 96, crosshairStart(256, 192))
        val imageWidth = thermalOutputSize(256, 384).width
        assertEquals(192, thermalOutputSize(256, 384).height)
        assertTrue(imageWidth > 256)
        val centre = crosshairFromTap(128f / imageWidth, 96f / 192f, 256, imageWidth, 192)
        assertEquals(128 to 96, centre)
        assertEquals(10 to 20, crosshairFromTap(10f / imageWidth, 20f / 192f, 256, imageWidth, 192))
        assertNull(crosshairFromTap(0.98f, 0.5f, 256, imageWidth, 192))
    }

    @Test
    fun minAndMaxLabelsStayInsideTheNarrowBar() {
        val pictureWidth = 256
        val bar = thermalBarWidth(144)
        assertEquals(72, bar)
        val preferred = thermalLabelTextSize(bar)
        val leftover = (bar - 32).toFloat()
        // "30.79°" at 0.22 × the 72 px bar is wider than the space to the right of +32.
        val wide = preferred * 3.4f
        assertTrue(wide > leftover)
        val available = (bar - 8).toFloat()
        val size = fittedLabelTextSize(preferred, wide, available)
        val fitted = wide * size / preferred
        assertTrue(fitted <= available)
        val x = thermalLabelX(pictureWidth, bar, fitted)
        assertTrue(x >= pictureWidth)
        assertTrue(x + fitted <= pictureWidth + bar - 4)
        assertEquals(pictureWidth + 32f, thermalLabelX(pictureWidth, bar, 20f), 0.01f)
    }

    @Test
    fun temperatureFileIsNamedWithTheTakeAndReferencedForTheStretch() {
        val name = temperatureFileName("CameraCast", "20261216-120000", 1)
        assertEquals("CameraCast-20261216-120000-temperatures.raw", name)
        assertEquals(
            "CameraCast-20261216-120000-temperatures-02.raw",
            temperatureFileName("CameraCast", "20261216-120000", 2),
        )
        val part = OtioPart(
            fileName = "CameraCast-20261216-120000-01.mp4",
            durationUs = 2_000_000L,
            startOfDayUs = 0L,
            gapBeforeUs = 0L,
            lost = false,
            lostReason = null,
            markers = emptyList(),
            frameRate = 25,
        )
        val otio = buildOtio(
            "CameraCast-20261216-120000",
            listOf(part),
            "CameraCast-20261216-120000-sync.wav",
            0L,
            true,
            0L,
            listOf(
                OtioTemperature(name, 0L, 25L, 40L, 0L, 25),
                OtioTemperature(name, 25L, 15L, 40L, 2_000_000L, 25),
            ),
        )
        assertTrue(otio.contains("\"OTIO_SCHEMA\":\"ExternalReference.1\""))
        assertTrue(otio.contains(name))
        assertTrue(otio.contains("../../Movies/Camera%20Cast/CameraCast-20261216-120000-01.mp4"))
        assertTrue(otio.contains("\"name\":\"Temperature\""))
        assertTrue(otio.contains("\"OTIO_SCHEMA\":\"Gap.1\""))
    }

    private fun load(path: String): ByteArray {
        val stream = javaClass.classLoader!!.getResourceAsStream(path) ?: error(path)
        return stream.use { it.readBytes() }
    }
}
