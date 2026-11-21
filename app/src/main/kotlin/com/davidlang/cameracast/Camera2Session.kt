package com.davidlang.cameracast

import android.content.Context
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.view.Surface
import kotlin.math.abs

/**
 * Camera2 at one exact size. Used only after CameraX missed that size, or when this
 * install already remembered the miss. A size the camera cannot stream fails the open.
 */
class Camera2Session(context: Context) {
    interface Callbacks {
        fun onOpened(sensorOrientation: Int, front: Boolean, flash: Boolean, minZoom: Float, maxZoom: Float)
        fun onFailed()
        fun onDisconnected()
    }

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var thread = HandlerThread("CameraCastCamera2")
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null
    private var request: CaptureRequest.Builder? = null
    private var characteristics: CameraCharacteristics? = null
    private var activeArray: Rect? = null
    private var minRatio = 1f
    private var maxRatio = 1f
    private var zoom = 1f
    private var flash = false
    private var closed = false

    fun supports(cameraId: String, size: FrameSize): Boolean {
        val chars = characteristics(cameraId) ?: return false
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return false
        val sizes = map.getOutputSizes(android.graphics.SurfaceTexture::class.java) ?: return false
        return sizes.any { it.width == size.width && it.height == size.height }
    }

    fun open(cameraId: String, size: FrameSize, target: Surface, fps: Int, initialZoom: Float, callbacks: Callbacks) {
        closed = false
        if (!supports(cameraId, size)) {
            callbacks.onFailed()
            return
        }
        ensureThread()
        val loop = handler ?: run {
            callbacks.onFailed()
            return
        }
        val chars = characteristics(cameraId)
        characteristics = chars
        activeArray = chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val range = zoomRange(chars)
        minRatio = range.first
        maxRatio = range.second
        zoom = initialZoom.coerceIn(minRatio, maxRatio)
        flash = chars?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        surface = target
        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (closed) {
                        camera.close()
                        return
                    }
                    device = camera
                    configure(camera, target, fps, chars, callbacks)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (device == camera) device = null
                    callbacks.onDisconnected()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (device == camera) device = null
                    callbacks.onFailed()
                }
            }, loop)
        } catch (_: Exception) {
            callbacks.onFailed()
        }
    }

    fun setZoomRatio(ratio: Float) {
        val next = ratio.coerceIn(minRatio, maxRatio)
        zoom = next
        applyRepeating()
    }

    fun setLinearZoom(linear: Float) {
        setZoomRatio(ratioFromLinear(linear, minRatio, maxRatio))
    }

    fun linearZoom(): Float = linearFromRatio(zoom, minRatio, maxRatio)

    fun zoomRatio(): Float = zoom

    fun activeArray(): Pair<Int, Int>? {
        val rect = activeArray ?: return null
        if (rect.width() < 2 || rect.height() < 2) return null
        return rect.width() to rect.height()
    }

    fun focus(x: Float, y: Float) {
        val builder = request ?: return
        val array = activeArray ?: return
        val nx = x.coerceIn(0f, 1f)
        val ny = y.coerceIn(0f, 1f)
        val side = (minOf(array.width(), array.height()) / 8).coerceAtLeast(32)
        val cx = array.left + (nx * array.width()).toInt()
        val cy = array.top + (ny * array.height()).toInt()
        val rect = Rect(
            (cx - side).coerceIn(array.left, array.right),
            (cy - side).coerceIn(array.top, array.bottom),
            (cx + side).coerceIn(array.left, array.right),
            (cy + side).coerceIn(array.top, array.bottom),
        )
        try {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(android.hardware.camera2.params.MeteringRectangle(rect, 1000)))
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(android.hardware.camera2.params.MeteringRectangle(rect, 1000)))
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            session?.capture(builder.build(), null, handler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            applyRepeating()
        } catch (_: Exception) {
        }
    }

    fun torch(on: Boolean): Boolean {
        if (!flash) return false
        val builder = request ?: return false
        return try {
            val mode = if (on) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            builder.set(CaptureRequest.FLASH_MODE, mode)
            applyRepeating()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun close() {
        closed = true
        val loop = handler
        val latch = java.util.concurrent.CountDownLatch(1)
        val task = Runnable {
            try {
                session?.close()
            } catch (_: Exception) {
            }
            session = null
            try {
                device?.close()
            } catch (_: Exception) {
            }
            device = null
            request = null
            latch.countDown()
        }
        if (loop != null) loop.post(task) else task.run()
        latch.await(1, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun configure(
        camera: CameraDevice,
        target: Surface,
        fps: Int,
        chars: CameraCharacteristics?,
        callbacks: Callbacks,
    ) {
        try {
            camera.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(capture: CameraCaptureSession) {
                    if (closed) {
                        capture.close()
                        return
                    }
                    session = capture
                    val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                    builder.addTarget(target)
                    val sensor = chars?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                    val front = chars?.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                    val chosen = fpsRange(chars, fps)
                    if (chosen != null) builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, chosen)
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    applyZoom(builder)
                    request = builder
                    try {
                        capture.setRepeatingRequest(builder.build(), null, handler)
                        callbacks.onOpened(sensor, front, flash, minRatio, maxRatio)
                    } catch (_: Exception) {
                        callbacks.onFailed()
                    }
                }

                override fun onConfigureFailed(capture: CameraCaptureSession) {
                    callbacks.onFailed()
                }
            }, handler)
        } catch (_: Exception) {
            callbacks.onFailed()
        }
    }

    private fun applyRepeating() {
        val builder = request ?: return
        val capture = session ?: return
        applyZoom(builder)
        try {
            capture.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) {
        }
    }

    private fun applyZoom(builder: CaptureRequest.Builder) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
                return
            } catch (_: Exception) {
            }
        }
        val array = activeArray ?: return
        builder.set(CaptureRequest.SCALER_CROP_REGION, zoomCrop(array, zoom))
    }

    private fun ensureThread() {
        if (!thread.isAlive) {
            thread = HandlerThread("CameraCastCamera2")
            thread.start()
            handler = Handler(thread.looper)
        } else if (handler == null) {
            handler = Handler(thread.looper)
        }
    }

    private fun characteristics(cameraId: String): CameraCharacteristics? = try {
        manager.getCameraCharacteristics(cameraId)
    } catch (_: CameraAccessException) {
        null
    } catch (_: Exception) {
        null
    }

    private fun zoomRange(chars: CameraCharacteristics?): Pair<Float, Float> {
        if (chars == null) return 1f to 1f
        if (Build.VERSION.SDK_INT >= 30) {
            val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (range != null && range.upper > range.lower) return range.lower to range.upper
        }
        val max = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        return 1f to max.coerceAtLeast(1f)
    }

    private fun fpsRange(chars: CameraCharacteristics?, fps: Int): Range<Int>? {
        val ranges = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        val exact = ranges.firstOrNull { it.lower == fps && it.upper == fps }
        if (exact != null) return exact
        val covers = ranges.filter { fps >= it.lower && fps <= it.upper }
        if (covers.isNotEmpty()) return covers.minBy { abs(it.upper - it.lower) }
        return ranges.maxByOrNull { it.upper }
    }
}

fun zoomCrop(array: Rect, ratio: Float): Rect {
    val use = ratio.coerceAtLeast(1f)
    val cropW = (array.width() / use).toInt().coerceAtLeast(1)
    val cropH = (array.height() / use).toInt().coerceAtLeast(1)
    val left = array.left + (array.width() - cropW) / 2
    val top = array.top + (array.height() - cropH) / 2
    return Rect(left, top, left + cropW, top + cropH)
}

fun ratioFromLinear(linear: Float, min: Float, max: Float): Float {
    if (max <= min) return min
    val t = linear.coerceIn(0f, 1f).toDouble()
    return (min * (max / min).toDouble().pow(t)).toFloat()
}

fun linearFromRatio(ratio: Float, min: Float, max: Float): Float {
    if (max <= min || ratio <= min) return 0f
    val span = kotlin.math.ln((max / min).toDouble())
    if (span == 0.0) return 0f
    return (kotlin.math.ln((ratio / min).toDouble()) / span).toFloat().coerceIn(0f, 1f)
}

private fun Double.pow(exp: Double): Double = kotlin.math.exp(kotlin.math.ln(this) * exp)
