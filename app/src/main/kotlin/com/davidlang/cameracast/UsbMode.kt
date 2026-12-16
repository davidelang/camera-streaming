package com.davidlang.cameracast

const val USB_ID_PREFIX = "usb:"
const val USB_PERMISSION = "com.davidlang.cameracast.USB_PERMISSION"
const val USB_VIDEO_CLASS = 14
const val USB_PIXEL_MJPEG = 1
const val USB_PIXEL_YUYV = 2

enum class UsbPixel { Mjpeg, Yuyv }

data class UsbMode(
    val pixel: UsbPixel,
    val width: Int,
    val height: Int,
    val fps: Int,
)

data class UsbAudioLayout(val channels: Int, val sampleRate: Int)

fun usbCameraId(deviceName: String): String = USB_ID_PREFIX + deviceName

fun isUsbCameraId(id: String): Boolean = id.startsWith(USB_ID_PREFIX)

fun usbDeviceName(id: String): String = id.removePrefix(USB_ID_PREFIX)

fun usbVideoClass(deviceClass: Int, interfaceClasses: IntArray): Boolean {
    if (deviceClass == USB_VIDEO_CLASS) return true
    return interfaceClasses.any { it == USB_VIDEO_CLASS }
}

/**
 * Tall YUYV mode for a thermal camera. The picture [chooseUsbMode] would open
 * is the short half of another YUYV mode of the same width. The capture stick
 * lists that pair beside larger picture modes, so its list is not thermal.
 */
fun thermalTallMode(modes: List<UsbMode>): UsbMode? {
    val picture = chooseUsbMode(modes, null) ?: return null
    if (picture.pixel != UsbPixel.Yuyv) return null
    val tall = modes.filter { other ->
        other !== picture &&
            other.pixel == UsbPixel.Yuyv &&
            other.width == picture.width &&
            other.height == picture.height * 2
    }
    if (tall.isEmpty()) return null
    val at30 = tall.filter { it.fps == 30 }
    return if (at30.isNotEmpty()) at30.first() else tall.maxBy { it.fps }
}

fun isThermalModes(modes: List<UsbMode>): Boolean = thermalTallMode(modes) != null

/** Thermal cameras open the tall mode. Every other camera uses [chooseUsbMode]. */
fun usbOpenMode(modes: List<UsbMode>, cap: FrameSize?): UsbMode? {
    thermalTallMode(modes)?.let { return it }
    return chooseUsbMode(modes, cap)
}

/**
 * Largest MJPEG mode that fits [cap]. A YUYV mode whose height is twice another
 * YUYV mode of the same width is skipped. When no MJPEG mode remains, a remaining
 * picture mode is used. At the chosen size, 30 fps is preferred.
 */
fun chooseUsbMode(modes: List<UsbMode>, cap: FrameSize?): UsbMode? {
    val picture = modes.filter { mode ->
        mode.width > 0 && mode.height > 0 && mode.fps > 0 && !doubleHeightYuyv(mode, modes)
    }
    if (picture.isEmpty()) return null
    val mjpeg = picture.filter { it.pixel == UsbPixel.Mjpeg }
    val pool = if (mjpeg.isNotEmpty()) mjpeg else picture
    val fitting = if (cap == null) {
        pool
    } else {
        val under = pool.filter { it.width <= cap.width && it.height <= cap.height }
        if (under.isNotEmpty()) under else listOf(pool.minBy { it.width.toLong() * it.height })
    }
    val largest = fitting.maxOf { it.width.toLong() * it.height }
    val sized = fitting.filter { it.width.toLong() * it.height == largest }
    val at30 = sized.filter { it.fps == 30 }
    return if (at30.isNotEmpty()) at30.first() else sized.maxBy { it.fps }
}

fun audioFormatChanged(rate: Int, channels: Int, nextRate: Int, nextChannels: Int): Boolean =
    rate != nextRate || channels != nextChannels

/**
 * Packet bytes decide the layout. A millisecond packet that matches both a
 * 96 kHz mono descriptor and 48 kHz stereo is stereo: that is what these chips send.
 */
fun usbAudioLayout(
    describedChannels: Int,
    describedRate: Int,
    packetBytes: Int,
    intervalUs: Int,
): UsbAudioLayout {
    val channels = describedChannels.coerceAtLeast(1)
    val rate = describedRate.coerceAtLeast(1)
    if (packetBytes <= 0 || intervalUs <= 0) return UsbAudioLayout(channels, rate)
    val bytesPerSec = packetBytes.toLong() * 1_000_000L / intervalUs
    fun matches(channelCount: Int, sampleRate: Int): Boolean =
        channelCount.toLong() * sampleRate * 2L == bytesPerSec
    if (matches(2, 48_000) && channels == 1 && rate == 96_000) return UsbAudioLayout(2, 48_000)
    if (matches(channels, rate)) return UsbAudioLayout(channels, rate)
    if (matches(2, 48_000)) return UsbAudioLayout(2, 48_000)
    if (matches(1, 48_000)) return UsbAudioLayout(1, 48_000)
    return UsbAudioLayout(channels, rate)
}

fun usbModesFromNative(values: IntArray): List<UsbMode> {
    val out = ArrayList<UsbMode>()
    var index = 0
    while (index + 3 < values.size) {
        val pixel = if (values[index] == USB_PIXEL_YUYV) UsbPixel.Yuyv else UsbPixel.Mjpeg
        out.add(UsbMode(pixel, values[index + 1], values[index + 2], values[index + 3]))
        index += 4
    }
    return out
}

private fun doubleHeightYuyv(mode: UsbMode, modes: List<UsbMode>): Boolean {
    if (mode.pixel != UsbPixel.Yuyv || mode.height % 2 != 0) return false
    val half = mode.height / 2
    return modes.any { other ->
        other !== mode &&
            other.pixel == UsbPixel.Yuyv &&
            other.width == mode.width &&
            other.height == half
    }
}
