package com.davidlang.cameracast

import android.content.Context
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import kotlin.math.roundToInt
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class UsbCameraChoice(val id: String, val productName: String)

fun listedUsbCameras(context: Context): List<UsbCameraChoice> {
    if (!UsbNative.available()) return emptyList()
    val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
    val out = ArrayList<UsbCameraChoice>()
    for (device in manager.deviceList.values) {
        val classes = IntArray(device.interfaceCount) { device.getInterface(it).interfaceClass }
        if (!usbVideoClass(device.deviceClass, classes)) continue
        val name = device.productName?.trim().orEmpty()
        out.add(UsbCameraChoice(usbCameraId(device.deviceName), name))
    }
    return out.sortedBy { it.id }
}

fun usbPermissionGranted(context: Context, id: String): Boolean {
    if (!isUsbCameraId(id)) return false
    val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
    val name = usbDeviceName(id)
    val device = manager.deviceList.values.firstOrNull { it.deviceName == name } ?: return false
    return manager.hasPermission(device)
}

/**
 * One USB video device. Frames are drawn on the fan the recorder already uses.
 * Audio is the packet layout when the stream opens.
 */
class UsbCapture(private val context: Context) {
    private var connection: UsbDeviceConnection? = null
    private var mode: UsbMode? = null
    private var layout: UsbAudioLayout? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    /** Bumped on stop so a decode still in flight cannot publish on the next open. */
    @Volatile private var streamGeneration = 0
    private val clockLock = Any()
    @Volatile var lastFrameMs: Long = 0L
    @Volatile var sawFrame: Boolean = false
    @Volatile var rawFrameMs: Long = 0L
    @Volatile var decodedFrameMs: Long = 0L
    private var zoomMin = 0
    private var zoomMax = 0
    private var zoomValue = -1
    private var pcmPending = ShortArray(0)
    private var vendorId = 0
    private var productId = 0
    private var thermalMode = false
    private var passPicture = true
    private var thermalGate: ThermalGate? = null
    private var loggedDecoded = false
    private var decodeFails = 0
    private var decodeFailLogMs = 0L
    @Volatile private var crossX = 0
    @Volatile private var crossY = 0
    @Volatile var onPcm: ((ShortArray) -> Unit)? = null
    @Volatile var onTemperature: ((ShortArray) -> Unit)? = null

    fun open(id: String): Boolean {
        if (!UsbNative.available() || !isUsbCameraId(id)) return false
        close()
        Log.i(TAG, "open $id")
        val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val device = manager.deviceList.values.firstOrNull { it.deviceName == usbDeviceName(id) } ?: return false
        if (!manager.hasPermission(device)) return false
        vendorId = device.vendorId
        productId = device.productId
        val opened = manager.openDevice(device) ?: return false
        val ok = try {
            UsbNative.open(opened.fileDescriptor)
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            Log.e(TAG, "open failed $id")
            opened.close()
            return false
        }
        connection = opened
        zoomMin = UsbNative.zoomMin()
        zoomMax = UsbNative.zoomMax()
        layout = if (try {
                UsbNative.audioOpen()
            } catch (_: Exception) {
                false
            }
        ) {
            usbAudioLayout(
                UsbNative.audioChannels(),
                UsbNative.audioRate(),
                UsbNative.audioPacketBytes(),
                UsbNative.audioIntervalUs(),
            )
        } else {
            null
        }
        return true
    }

    fun modes(): List<UsbMode> {
        if (connection == null) return emptyList()
        val list = try {
            usbModesFromNative(UsbNative.modes())
        } catch (_: Exception) {
            emptyList()
        }
        Log.i(TAG, "modes ${list.size}")
        return list
    }

    fun audioLayout(): UsbAudioLayout? = layout

    /** 1x when the camera has no zoom control. Otherwise its own range. */
    fun zoomRange(): Pair<Float, Float> {
        if (zoomMin <= 0 || zoomMax <= zoomMin) return 1f to 1f
        return 1f to (zoomMax.toFloat() / zoomMin.toFloat())
    }

    /** ++ and --. A fraction of one control unit is truncated; + and - use [stepOneFramePixel]. */
    fun setLinearZoom(linear: Float) {
        if (zoomMax <= zoomMin) return
        val clamped = linear.coerceIn(0f, 1f)
        val value = zoomMin + ((zoomMax - zoomMin) * clamped).toInt()
        applyZoom(value)
    }

    /**
     * + and -. Sets the next integer zoom that changes the frame crop and returns that
     * ratio. A camera with no zoom control stays at 1x.
     */
    fun stepOneFramePixel(width: Int, height: Int, zoomIn: Boolean): Float {
        if (zoomMax <= zoomMin || zoomMin <= 0) return 1f
        val next = ZoomStep.nextUsbControl(heldZoom(), zoomMin, zoomMax, width, height, zoomIn)
        applyZoom(next)
        return next.toFloat() / zoomMin.toFloat()
    }

    private fun heldZoom(): Int {
        if (zoomValue < zoomMin || zoomValue > zoomMax) return zoomMin
        return zoomValue
    }

    private fun applyZoom(value: Int) {
        if (zoomMax <= zoomMin) return
        val next = value.coerceIn(zoomMin, zoomMax)
        zoomValue = next
        try {
            UsbNative.setZoom(next)
        } catch (_: Exception) {
        }
    }

    fun setZoomRatio(ratio: Float) {
        val (low, high) = zoomRange()
        if (high <= low || zoomMin <= 0) return
        val clamped = ratio.coerceIn(low, high)
        val value = (clamped.toDouble() * zoomMin.toDouble()).roundToInt()
        applyZoom(value)
    }

    fun setCrosshair(x: Int, y: Int) {
        crossX = x
        crossY = y
    }

    /** Warm-up hold-back for this device. Zero when it has none. */
    fun holdbackMs(): Long = thermalWarmupMs(vendorId, productId)

    fun clearStallClocks() {
        synchronized(clockLock) {
            sawFrame = false
            lastFrameMs = 0L
            rawFrameMs = 0L
            decodedFrameMs = 0L
        }
    }

    fun start(chosen: UsbMode, fan: FrameFan, thermal: Boolean = false): Boolean {
        stopStream()
        clearStallClocks()
        loggedDecoded = false
        decodeFails = 0
        decodeFailLogMs = 0L
        if (connection == null) return false
        val pixel = if (chosen.pixel == UsbPixel.Yuyv) USB_PIXEL_YUYV else USB_PIXEL_MJPEG
        val started = try {
            UsbNative.start(pixel, chosen.width, chosen.height, chosen.fps)
        } catch (_: Exception) {
            false
        }
        if (!started) {
            Log.e(TAG, "stream start failed ${chosen.width}x${chosen.height}")
            return false
        }
        mode = chosen
        pcmPending = ShortArray(0)
        thermalMode = thermal
        passPicture = !thermal
        thermalGate = if (thermal) ThermalGate(thermalWarmupMs(vendorId, productId)) else null
        if (thermal) {
            val start = crosshairStart(chosen.width, chosen.height / 2)
            crossX = start.first
            crossY = start.second
        }
        val generation = streamGeneration
        running = true
        val worker = Thread({ pump(chosen, fan, generation) }, "CameraCastUsb")
        thread = worker
        worker.start()
        return true
    }

    fun stopStream() {
        running = false
        synchronized(clockLock) {
            streamGeneration += 1
        }
        val worker = thread
        thread = null
        if (worker != null && Thread.currentThread() !== worker) {
            while (worker.isAlive) {
                try {
                    worker.join()
                } catch (_: InterruptedException) {
                    continue
                }
                break
            }
        }
        if (connection != null) {
            try {
                UsbNative.stop()
            } catch (_: Exception) {
            }
        }
        mode = null
    }

    fun close() {
        val was = connection != null || running
        stopStream()
        layout = null
        zoomMin = 0
        zoomMax = 0
        zoomValue = -1
        pcmPending = ShortArray(0)
        vendorId = 0
        productId = 0
        thermalMode = false
        passPicture = true
        thermalGate = null
        clearStallClocks()
        if (was) Log.i(TAG, "close")
        if (UsbNative.available()) {
            try {
                UsbNative.close()
            } catch (_: Exception) {
            }
        }
        try {
            connection?.close()
        } catch (_: Exception) {
        }
        connection = null
    }

    private fun pump(chosen: UsbMode, fan: FrameFan, generation: Int) {
        var video = ByteArray(256 * 1024)
        var audio = ByteArray(16 * 1024)
        while (running && generation == streamGeneration) {
            val n = try {
                UsbNative.takeFrame(video)
            } catch (_: Exception) {
                0
            }
            if (generation != streamGeneration) break
            if (n < 0) {
                video = ByteArray(-n)
            } else if (n > 0) {
                val now = SystemClock.elapsedRealtime()
                if (!markRaw(generation, now)) break
                if (thermalMode) deliverThermal(chosen, video, n, fan, generation) else deliverPlain(chosen, video, n, fan, generation)
            }
            if (generation != streamGeneration) break
            val layout = this.layout
            if (layout != null) {
                if (passPicture) {
                    val audioN = try {
                        UsbNative.takeAudio(audio)
                    } catch (_: Exception) {
                        0
                    }
                    if (audioN > 0) pushPcm(audio, audioN, layout.channels)
                } else {
                    // The native buffer drops audio past 256KB. Read the discarded span out
                    // so the first kept picture is not paired with it.
                    while (running) {
                        val audioN = try {
                            UsbNative.takeAudio(audio)
                        } catch (_: Exception) {
                            0
                        }
                        if (audioN <= 0 || audioN < audio.size) break
                    }
                }
            }
            if (n == 0) {
                try {
                    Thread.sleep(4)
                } catch (_: Exception) {
                    return
                }
            }
        }
    }

    private fun deliverPlain(chosen: UsbMode, video: ByteArray, n: Int, fan: FrameFan, generation: Int) {
        val kind = try {
            UsbNative.frameKind()
        } catch (_: Exception) {
            USB_PIXEL_MJPEG
        }
        val bitmap = decodeUsbBitmap(chosen, kind, video, n)
        if (generation != streamGeneration) {
            bitmap?.recycle()
            return
        }
        if (bitmap == null) {
            noteDecodeFail(generation)
            return
        }
        if (!noteDecoded(generation)) {
            bitmap.recycle()
            return
        }
        fan.drawBitmap(bitmap)
    }

    private fun deliverThermal(chosen: UsbMode, video: ByteArray, n: Int, fan: FrameFan, generation: Int) {
        val samples = temperatures(video, n, chosen.width, chosen.height)
        if (generation != streamGeneration) return
        if (samples == null) {
            noteDecodeFail(generation)
            return
        }
        if (!noteDecoded(generation)) return
        val blank = pictureHalfBlank(video, n, chosen.width, chosen.height)
        val keep = thermalGate?.keep(lastFrameMs, blank) ?: false
        if (!keep) return
        if (generation != streamGeneration) return
        passPicture = true
        val image = composeThermal(samples, chosen.width, chosen.height / 2, crossX, crossY) ?: return
        val bitmap = thermalBitmap(image)
        if (generation != streamGeneration) {
            bitmap.recycle()
            return
        }
        fan.drawBitmap(bitmap)
        onTemperature?.invoke(samples)
    }

    private fun pushPcm(bytes: ByteArray, length: Int, channels: Int) {
        val samples = length / 2
        if (samples <= 0) return
        val fresh = ShortArray(samples)
        ByteBuffer.wrap(bytes, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(fresh)
        val combined = ShortArray(pcmPending.size + fresh.size)
        pcmPending.copyInto(combined)
        fresh.copyInto(combined, pcmPending.size)
        val frame = 1024 * channels.coerceAtLeast(1)
        var offset = 0
        val sink = onPcm
        while (offset + frame <= combined.size) {
            sink?.invoke(combined.copyOfRange(offset, offset + frame))
            offset += frame
        }
        pcmPending = if (offset == 0) combined else combined.copyOfRange(offset, combined.size)
    }

    /** False when this decode belongs to a stream that has already stopped. */
    private fun noteDecoded(generation: Int): Boolean {
        synchronized(clockLock) {
            if (generation != streamGeneration) return false
            val now = lastFrameMs
            if (now == 0L) return false
            decodedFrameMs = now
            if (!loggedDecoded) {
                loggedDecoded = true
                Log.i(TAG, "decoded frame")
            }
            return true
        }
    }

    private fun markRaw(generation: Int, now: Long): Boolean {
        synchronized(clockLock) {
            if (generation != streamGeneration) return false
            lastFrameMs = now
            rawFrameMs = now
            sawFrame = true
            return true
        }
    }

    private fun noteDecodeFail(generation: Int) {
        if (generation != streamGeneration) return
        decodeFails += 1
        val now = SystemClock.elapsedRealtime()
        if (decodeFails == 1 || now - decodeFailLogMs >= 1_000L) {
            decodeFailLogMs = now
            Log.i(TAG, "decode fail $decodeFails")
        }
    }

    companion object {
        private const val TAG = "CameraCastUsb"
    }
}
