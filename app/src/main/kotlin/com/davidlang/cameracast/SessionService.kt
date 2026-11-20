package com.davidlang.cameracast

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import org.json.JSONObject
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

enum class Phase { Idle, Preview, Recording, Paused, Finalizing }

data class LensChoice(val front: Boolean, val intrinsic: Float, val label: String)

data class SessionSnapshot(
    val phase: Phase,
    val zoomRatio: Float,
    val minZoom: Float,
    val maxZoom: Float,
    val linearZoom: Float,
    val lenses: List<LensChoice>,
    val activeFront: Boolean,
    val activeIntrinsic: Float,
    val message: String?,
    val saveFailed: Boolean,
    val frameWidth: Int,
    val frameHeight: Int,
    val cameraBlocked: Boolean,
    val cameraFault: CameraOpenFault?,
)

/**
 * Owns the CameraX session and the file. Pause stops the current segment.
 * Resume starts the next one. Finalize inserts one blank silent span for each gap.
 */
class SessionService : LifecycleService() {
    inner class LocalBinder : Binder() {
        fun service(): SessionService = this@SessionService
    }

    private val binder = LocalBinder()
    private val main by lazy { ContextCompat.getMainExecutor(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var previewUse: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recorder: Recorder? = null
    /** Quality the open take's VideoCapture was built with. Null when no take is open. */
    private var takeQuality: Quality? = null
    private var camera: Camera? = null
    private var active: CameraInfo? = null
    private var pendingSurface: Preview.SurfaceProvider? = null
    private var previewLimit: FrameSize? = null
    private var rotation = Surface.ROTATION_0
    private var phase = Phase.Idle
    private var recording: Recording? = null
    private var segmentActive = false
    private var userPaused = false
    private var stopAfterFinalize = false
    private var switchAfterFinalize = false
    private var pendingInfo: CameraInfo? = null
    private var holdStartNs = 0L
    private var nextGapUs = 0L
    private var trailingUs = 0L
    private var recordAudio = false
    private var awaitFirstMark = false
    private var volumeBump = true
    private var markOffsetMs = 0L
    private var markWallClockMs = 0L
    private var restoreVolume: Int? = null
    private var markTrack: AudioTrack? = null
    private var torchPulsed = false
    private var switching = false
    private var stopping = false
    private var screenOff = false
    private var cameraClosed = false
    private var warned15 = false
    private var warned5 = false
    private var generation = 0
    private var message: String? = null
    private var saveFailed = false
    private var cameraBlocked = false
    private var cameraFault: CameraOpenFault? = null
    private var outputLive = false
    private var accepted = false
    private var exitListener: (() -> Unit)? = null
    private var zoomRatio = 1f
    private var minZoom = 1f
    private var maxZoom = 1f
    private var linearZoom = 0f
    private var currentFile: File? = null
    private var currentGap = 0L
    private var pendingUri: android.net.Uri? = null
    private var displayName: String? = null
    private val segments = ArrayList<TakeSegment>()
    var listener: ((SessionSnapshot) -> Unit)? = null
    var syncFlash: ((Long) -> Unit)? = null

    private val endMark = Runnable { finishMark() }
    private val endTorch = Runnable {
        if (torchPulsed) {
            torchPulsed = false
            setTorch(false)
        }
    }

    private val storageTick = object : Runnable {
        override fun run() {
            if (phase != Phase.Recording && phase != Phase.Paused) return
            if (lowStorage()) {
                message = S("Storage is low. The recording was saved.")
                stopRecording()
            } else {
                handler.postDelayed(this, 5_000)
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            screenOff = intent?.action == Intent.ACTION_SCREEN_OFF
            if (screenOff) finalizeIfScreenOffAndCameraLost()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            if (phase != Phase.Recording && phase != Phase.Paused) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return
            val pct = level * 100 / scale
            if (pct <= 5 && !warned5) {
                warned5 = true
                warned15 = true
                message = S("Battery is at 5 percent.")
                publish()
                updateNotification()
            } else if (pct <= 15 && !warned15) {
                warned15 = true
                message = S("Battery is at 15 percent.")
                publish()
                updateNotification()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!cameraPermitted()) {
            stopSelf()
            return
        }
        accepted = true
        (application as CameraCastApp).attachSession(this)
        createChannel()
        startInForeground()
        val screenFilter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        ContextCompat.registerReceiver(this, screenReceiver, screenFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (!accepted) return@addListener
            try {
                provider = future.get()
            } catch (e: Exception) {
                Log.e(TAG, "camera provider ${e.message}")
                blockCamera(CameraOpenFault.CouldNotOpen)
                return@addListener
            }
            if (provider?.availableCameraInfos.isNullOrEmpty()) {
                blockCamera(CameraOpenFault.NoCamera)
                return@addListener
            }
            val surface = pendingSurface
            if (surface != null && camera == null) ensurePreview(surface, rotation)
        }, mainExecutor())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (!cameraPermitted() || !accepted) {
            stopSelf()
            return Service.START_NOT_STICKY
        }
        startInForeground()
        when (intent?.action) {
            ACTION_PAUSE -> if (writingFrames()) pause()
            ACTION_RESUME -> if (phase == Phase.Paused) resume()
            ACTION_STOP -> if (phase == Phase.Recording || phase == Phase.Paused) stopRecording()
        }
        return Service.START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (phase != Phase.Recording && phase != Phase.Paused && phase != Phase.Finalizing) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(storageTick)
        finishMark()
        if (accepted) {
            try {
                provider?.unbindAll()
            } catch (_: Exception) {
            }
            camera = null
            (application as CameraCastApp).detachSession(this)
        }
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
        if (accepted) stopForegroundNow()
        io.shutdown()
        super.onDestroy()
    }

    /** Drops the camera at once when the app has left and nothing is live. */
    fun onAppBackground() {
        if (keepsRunning()) return
        releaseBecauseIdle()
    }

    fun noteOutput(live: Boolean) {
        outputLive = live
    }

    private fun keepsRunning(): Boolean =
        phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing || outputLive

    private fun releaseBecauseIdle() {
        if (keepsRunning()) return
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        previewUse = null
        pendingSurface = null
        phase = Phase.Idle
        stopForegroundNow()
        stopSelf()
    }

    fun blankPreviewOnPause(): Boolean = SettingsStore(this).blankPreviewOnPause

    /**
     * Caps the one preview to [mode] when the setting is on. [mode] is null when no
     * presentation is showing. Rebinding would drop an open take, so a change during
     * recording waits until the preview is bound again.
     */
    fun updatePreviewCap(mode: FrameSize?) {
        val next = previewCapSize(SettingsStore(this).capPreviewToDisplay, mode != null, mode)
        if (next == previewLimit) return
        previewLimit = next
        if (phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing) return
        val info = active ?: return
        if (pendingSurface == null || provider == null) return
        replacePreview(info)
    }

    /**
     * The recorded size changed. Rebinding would drop an open take, so a change
     * during recording waits until the preview is bound again.
     */
    fun updateRecordingPreview() {
        if (phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing) return
        val info = active ?: return
        if (pendingSurface == null || provider == null) return
        replacePreview(info)
    }

    fun ensurePreview(surface: Preview.SurfaceProvider, rotation: Int) {
        pendingSurface = surface
        this.rotation = rotation
        val infos = provider?.availableCameraInfos ?: return
        if (infos.isEmpty()) {
            blockCamera(CameraOpenFault.NoCamera)
            return
        }
        if (camera == null || phase == Phase.Idle) {
            val info = choose(infos)
            if (info == null) {
                blockCamera(CameraOpenFault.NoCamera)
                return
            }
            active = info
            val preview = buildPreview().also { previewUse = it }
            preview.setSurfaceProvider(surface)
            preview.setTargetRotation(rotation)
            bind(info, withVideo = false)
            if (cameraBlocked) return
            phase = Phase.Preview
            publish()
            updateNotification()
        } else {
            val preview = previewUse ?: buildPreview().also { previewUse = it }
            preview.setSurfaceProvider(surface)
            preview.setTargetRotation(rotation)
        }
    }

    fun updateRotation(rotation: Int) {
        this.rotation = rotation
        previewUse?.setTargetRotation(rotation)
        videoCapture?.targetRotation = rotation
    }

    fun writingFrames(): Boolean = phase == Phase.Recording && segmentActive && !userPaused

    fun startRecording() {
        if (phase != Phase.Preview || active == null) return
        if (storageDeniesRecording(Build.VERSION.SDK_INT, writeStorageGranted())) return
        if (lowStorage()) {
            message = S("Storage is too low to record.")
            publish()
            updateNotification()
            return
        }
        val info = active ?: return
        warned15 = false
        warned5 = false
        stopping = false
        cameraClosed = false
        val store = SettingsStore(this)
        val mic = hasMic()
        recordAudio = store.recordAudio && mic
        saveFailed = false
        if (message == saveFailureSentence()) message = null
        if (store.recordAudio && !mic && !SettingsStore(this).micWarned) {
            SettingsStore(this).micWarned = true
            message = S("Recording without microphone audio.")
        }
        createPending()
        recorder = Recorder.Builder().setQualitySelector(qualitySelector(info, SettingsStore(this).qualityCap)).build()
        videoCapture = VideoCapture.Builder(recorder!!)
            .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
            .setTargetRotation(rotation)
            .build()
        updateForegroundType()
        bind(info, withVideo = true)
        segments.clear()
        nextGapUs = 0L
        trailingUs = 0L
        awaitFirstMark = true
        markOffsetMs = 0L
        markWallClockMs = 0L
        volumeBump = SettingsStore(this).volumeBump
        startSegment()
        handler.removeCallbacks(storageTick)
        handler.postDelayed(storageTick, 5_000)
    }

    fun pause() {
        if (!writingFrames()) return
        userPaused = true
        holdStartNs = System.nanoTime()
        stopSegment()
    }

    fun resume() {
        if (phase != Phase.Paused && !userPaused) return
        if (segmentActive) return
        userPaused = false
        armGap()
        startSegment()
    }

    fun stopRecording() {
        if (phase != Phase.Recording && phase != Phase.Paused) return
        if (stopping && !segmentActive && phase == Phase.Finalizing) return
        stopping = true
        handler.removeCallbacks(storageTick)
        if (segmentActive) {
            stopAfterFinalize = true
            if (userPaused) trailingUs = currentHoldUs()
            stopSegment()
            return
        }
        trailingUs = if (userPaused) currentHoldUs() else 0L
        finishTake()
    }

    /** Finishes an open take, then runs [done]. Preview leaves without deleting a movie. */
    fun shutdown(done: () -> Unit) {
        if (phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing) {
            exitListener = done
            if (phase != Phase.Finalizing) stopRecording()
            return
        }
        done()
    }

    fun selectLens(front: Boolean, intrinsic: Float, breakSpan: Boolean) {
        val infos = provider?.availableCameraInfos
        val info = infos?.firstOrNull { matches(it, front, intrinsic) }
        val current = active
        val same = current != null && info != null && matches(current, front, intrinsic)
        if (writingFrames() && !breakSpan && !same) return
        val store = SettingsStore(this)
        if (front) {
            store.preferFront = true
        } else {
            store.preferFront = false
            store.rearIntrinsic = intrinsic
        }
        if (info == null || same) {
            publish()
            return
        }
        if (!writingFrames()) {
            active = info
            retargetPreview()
            bind(info, withVideo = videoCapture != null && phase != Phase.Preview && phase != Phase.Idle)
            publish()
            return
        }
        pendingInfo = info
        switchAfterFinalize = true
        holdStartNs = System.nanoTime()
        stopSegment()
    }

    fun switchToward(longer: Boolean) {
        val info = active ?: return
        if (facingOf(info) != CameraSelector.LENS_FACING_BACK) return
        val backs = provider?.availableCameraInfos.orEmpty()
            .filter { facingOf(it) == CameraSelector.LENS_FACING_BACK }
            .sortedBy { it.intrinsicZoomRatio }
        val index = backs.indexOfFirst { abs(it.intrinsicZoomRatio - info.intrinsicZoomRatio) < 0.05f }
        if (index < 0) return
        val next = if (longer) index + 1 else index - 1
        if (next !in backs.indices) return
        selectLens(front = false, intrinsic = backs[next].intrinsicZoomRatio, breakSpan = true)
    }

    fun setLinearZoom(linear: Float) {
        camera?.cameraControl?.setLinearZoom(linear.coerceIn(0f, 1f))
    }

    fun setZoomRatio(ratio: Float) {
        val state = camera?.cameraInfo?.zoomState?.value
        val next = if (state == null) ratio else ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        camera?.cameraControl?.setZoomRatio(next)
    }

    /** Moves linear zoom by [delta]. A step past either end stays at 0 or 1. */
    fun stepLinearZoom(delta: Float) {
        val state = camera?.cameraInfo?.zoomState?.value ?: return
        setLinearZoom(ZoomStep.next(state.linearZoom, delta))
    }

    fun focusAt(x: Float, y: Float, factory: MeteringPointFactory) {
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        try {
            camera?.cameraControl?.startFocusAndMetering(action)
        } catch (_: Exception) {
        }
    }

    fun snapshot(): SessionSnapshot {
        val info = active
        val front = info != null && facingOf(info) == CameraSelector.LENS_FACING_FRONT
        val intrinsic = info?.intrinsicZoomRatio ?: 1f
        val frame = displayedFrame()
        return SessionSnapshot(
            phase = phase,
            zoomRatio = zoomRatio,
            minZoom = minZoom,
            maxZoom = maxZoom,
            linearZoom = linearZoom,
            lenses = provider?.availableCameraInfos?.let { choices(it) } ?: emptyList(),
            activeFront = front,
            activeIntrinsic = intrinsic,
            message = message,
            saveFailed = saveFailed,
            frameWidth = frame.first,
            frameHeight = frame.second,
            cameraBlocked = cameraBlocked,
            cameraFault = if (cameraBlocked) cameraFault else null,
        )
    }

    private fun displayedFrame(): Pair<Int, Int> {
        val info = previewUse?.resolutionInfo ?: return 0 to 0
        val size = info.resolution
        if (size.width <= 0 || size.height <= 0) return 0 to 0
        val swap = info.rotationDegrees % 180 != 0
        return if (swap) size.height to size.width else size.width to size.height
    }

    private fun saveFailureSentence() = S("The recording could not be saved.")

    private fun startSegment() {
        val activeRecorder = recorder ?: return
        val file = File(cacheDir, "segment-${System.nanoTime()}.mp4")
        currentFile = file
        currentGap = nextGapUs
        nextGapUs = 0L
        val options = FileOutputOptions.Builder(file).build()
        var pending = activeRecorder.prepareRecording(this, options)
        if (recordAudio) pending = pending.withAudioEnabled()
        segmentActive = true
        userPaused = false
        phase = Phase.Recording
        updateForegroundType()
        recording = pending.start(mainExecutor()) { event -> onRecordEvent(event) }
        publish()
        updateNotification()
    }

    private fun stopSegment() {
        try {
            recording?.stop()
        } catch (_: Exception) {
            segmentActive = false
        }
    }

    private fun onRecordEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                val started = SystemClock.elapsedRealtime()
                segmentActive = true
                phase = Phase.Recording
                if (awaitFirstMark) {
                    awaitFirstMark = false
                    beginMark(started)
                }
                publish()
                updateNotification()
            }
            is VideoRecordEvent.Finalize -> onFinalize(event.error)
            else -> Unit
        }
    }

    private fun onFinalize(error: Int) {
        segmentActive = false
        recording = null
        val file = currentFile
        if (error != VideoRecordEvent.Finalize.ERROR_NONE) {
            Log.e(TAG, "finalize error $error")
        }
        if (file != null && error == VideoRecordEvent.Finalize.ERROR_NONE && file.length() > 0L) {
            segments.add(TakeSegment(file, currentGap))
        } else {
            if (error == VideoRecordEvent.Finalize.ERROR_NONE) Log.e(TAG, "finalize empty file")
            file?.delete()
            saveFailed = true
            message = saveFailureSentence()
        }
        currentFile = null
        when {
            stopAfterFinalize -> {
                stopAfterFinalize = false
                finishTake()
            }
            switchAfterFinalize -> {
                switchAfterFinalize = false
                armGap()
                val info = pendingInfo
                pendingInfo = null
                if (info != null) {
                    active = info
                    retargetPreview()
                    bind(info, withVideo = true)
                }
                startSegment()
            }
            userPaused -> {
                phase = Phase.Paused
                publish()
                updateNotification()
            }
            else -> {
                if (segments.isEmpty()) {
                    returnToPreview()
                } else if (stopping) {
                    finishTake()
                }
            }
        }
    }

    private fun armGap() {
        val gapNs = PauseSpan.length(holdStartNs, System.nanoTime())
        nextGapUs = PauseSpan.blankTimestamps(0L, gapNs / 1000L).span
    }

    private fun currentHoldUs(): Long {
        val gapNs = PauseSpan.length(holdStartNs, System.nanoTime())
        return PauseSpan.blankTimestamps(0L, gapNs / 1000L).span
    }

    private fun finishTake() {
        if (phase == Phase.Finalizing) return
        phase = Phase.Finalizing
        userPaused = false
        publish()
        updateNotification()
        val segs = segments.toList()
        val trailing = trailingUs
        val uri = pendingUri
        val name = displayName
        val offset = markOffsetMs
        val wall = markWallClockMs
        segments.clear()
        trailingUs = 0L
        pendingUri = null
        if (segs.isEmpty()) {
            abandon(uri)
            saveFailed = true
            message = saveFailureSentence()
            returnToPreview()
            return
        }
        io.execute {
            val out = File(cacheDir, "take-${System.nanoTime()}.mp4")
            val outcome = try {
                joinTakes(segs, trailing, out, offset)
            } catch (e: Exception) {
                Log.e(TAG, "joinTakes ${e.message}")
                JoinOutcome(false, false, false)
            }
            if (!outcome.ok) Log.e(TAG, "joinTakes failed")
            val saved = if (outcome.ok && out.isFile && out.length() > 0L) writeStore(out, uri, name) else null
            if (saved == null) abandon(uri)
            if (saved != null && name != null) {
                try {
                    writeSidecar(saved, name, offset, wall, outcome.micRecorded, outcome.digitalMark)
                } catch (e: Exception) {
                    Log.e(TAG, "writeSidecar ${e.message}")
                }
            }
            segs.forEach { it.file.delete() }
            out.delete()
            mainExecutor().execute {
                if (saved == null) {
                    saveFailed = true
                    message = saveFailureSentence()
                } else {
                    saveFailed = false
                    if (message == saveFailureSentence()) message = null
                }
                returnToPreview()
            }
        }
    }

    private fun returnToPreview() {
        stopping = false
        recordAudio = false
        awaitFirstMark = false
        videoCapture = null
        recorder = null
        takeQuality = null
        val info = active
        val surface = pendingSurface
        if (info != null && surface != null && provider != null) {
            previewUse = buildPreview()
            previewUse?.setSurfaceProvider(surface)
            previewUse?.setTargetRotation(rotation)
            bind(info, withVideo = false)
            phase = Phase.Preview
        } else {
            phase = Phase.Idle
        }
        updateForegroundType()
        publish()
        updateNotification()
        val exit = exitListener
        exitListener = null
        exit?.invoke()
    }

    private fun bind(info: CameraInfo, withVideo: Boolean) {
        val cameraProvider = provider ?: return
        val preview = previewUse ?: return
        switching = true
        val gen = ++generation
        try {
            cameraProvider.unbindAll()
            camera = if (withVideo && videoCapture != null) {
                cameraProvider.bindToLifecycle(this, selector(info), preview, videoCapture)
            } else {
                cameraProvider.bindToLifecycle(this, selector(info), preview)
            }
            active = info
            val bound = camera ?: return
            bound.cameraInfo.zoomState.observe(this) { state ->
                if (gen != generation || state == null) return@observe
                zoomRatio = state.zoomRatio
                minZoom = state.minZoomRatio
                maxZoom = state.maxZoomRatio
                linearZoom = state.linearZoom
                publish()
            }
            bound.cameraInfo.cameraState.observe(this) { state ->
                if (gen != generation || state == null) return@observe
                onCameraState(state)
            }
        } catch (e: Exception) {
            Log.e(TAG, "bind ${e.message}")
            if (phase != Phase.Recording && phase != Phase.Paused && phase != Phase.Finalizing) {
                blockCamera(CameraOpenFault.CouldNotOpen)
            } else {
                message = S("Camera Cast needs the camera to show the preview.")
            }
        } finally {
            switching = false
        }
    }

    private fun blockCamera(fault: CameraOpenFault) {
        if (cameraBlocked) return
        if (phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing) return
        cameraFault = fault
        cameraBlocked = true
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        phase = Phase.Idle
        publish()
    }

    private fun onCameraState(state: CameraState) {
        if (switching || stopping) return
        if (phase != Phase.Recording && phase != Phase.Paused) {
            val code = state.error?.code
            if (code != null) {
                val fault = cameraFaultFor(code)
                if (fault != null) blockCamera(fault)
            }
            return
        }
        if (state.type == CameraState.Type.OPEN) cameraClosed = false
        if (state.type == CameraState.Type.CLOSED) cameraClosed = true
        val lost = state.error != null || (screenOff && cameraClosed)
        if (!lost) return
        message = if (screenOff) {
            S("The screen turned off and the camera was lost. The recording was saved.")
        } else {
            S("The camera was lost. The recording was saved.")
        }
        stopRecording()
    }

    private fun finalizeIfScreenOffAndCameraLost() {
        if (switching || stopping || !screenOff || !cameraClosed) return
        if (phase != Phase.Recording && phase != Phase.Paused) return
        message = S("The screen turned off and the camera was lost. The recording was saved.")
        stopRecording()
    }

    private fun choose(infos: List<CameraInfo>): CameraInfo? {
        val store = SettingsStore(this)
        val fronts = infos.filter { facingOf(it) == CameraSelector.LENS_FACING_FRONT }
        val backs = infos.filter { facingOf(it) == CameraSelector.LENS_FACING_BACK }
        if (store.preferFront && fronts.isNotEmpty()) {
            return fronts.minByOrNull { abs(it.intrinsicZoomRatio - 1f) }
        }
        if (backs.isNotEmpty()) {
            return backs.minByOrNull { abs(it.intrinsicZoomRatio - store.rearIntrinsic) }
        }
        return infos.firstOrNull()
    }

    private fun choices(infos: List<CameraInfo>): List<LensChoice> {
        val backs = infos.filter { facingOf(it) == CameraSelector.LENS_FACING_BACK }.sortedBy { it.intrinsicZoomRatio }
        val fronts = infos.filter { facingOf(it) == CameraSelector.LENS_FACING_FRONT }
        val values = backs.map { it.intrinsicZoomRatio }
        val list = ArrayList<LensChoice>()
        for (info in backs) list.add(LensChoice(false, info.intrinsicZoomRatio, rearLabel(info.intrinsicZoomRatio, values)))
        val front = fronts.firstOrNull()
        if (front != null) list.add(LensChoice(true, front.intrinsicZoomRatio, S("Front")))
        return list
    }

    private fun rearLabel(intrinsic: Float, all: List<Float>): String {
        if (all.size <= 1) return S("Back")
        val min = all.min()
        val max = all.max()
        return when {
            intrinsic <= min + 0.05f && intrinsic < 0.95f -> S("Wide")
            intrinsic >= max - 0.05f && intrinsic > 1.05f -> S("Long")
            else -> S("Main")
        }
    }

    /**
     * Builds a new Preview for [active]. During an open take that size is the
     * VideoCapture quality, not the new lens's own recording size.
     */
    private fun retargetPreview() {
        val surface = pendingSurface ?: return
        previewUse = buildPreview()
        previewUse?.setSurfaceProvider(surface)
        previewUse?.setTargetRotation(rotation)
    }

    private fun replacePreview(info: CameraInfo) {
        val surface = pendingSurface ?: return
        previewUse = buildPreview()
        previewUse?.setSurfaceProvider(surface)
        previewUse?.setTargetRotation(rotation)
        bind(info, withVideo = false)
    }

    private fun buildPreview(): Preview {
        val builder = Preview.Builder()
        val info = active
        val recording = if (info != null) previewRecordingFrame(info) else null
        if (recording != null) {
            val cap = previewLimit
            val target = cappedRecordingBox(recording, cap)
            val selector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(target.width, target.height),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    ),
                )
                .setResolutionFilter { sizes, _ ->
                    val frames = sizes.map { FrameSize(it.width, it.height) }
                    orderPreviewSizes(frames, recording, cap).map { frame -> Size(frame.width, frame.height) }
                }
            builder.setResolutionSelector(selector.build())
        }
        return builder.build()
    }

    private fun recordingQualities(info: CameraInfo): List<Pair<Quality, FrameSize>> {
        val caps = Recorder.getVideoCapabilities(info)
        return caps.getSupportedQualities(DynamicRange.SDR).mapNotNull { quality ->
            val size = QualitySelector.getResolution(info, quality) ?: return@mapNotNull null
            quality to FrameSize(size.width, size.height)
        }
    }

    private fun recordingSize(info: CameraInfo): FrameSize? {
        val pairs = recordingQualities(info)
        if (pairs.isEmpty()) return null
        return selectRecordingSize(pairs.map { it.second }, SettingsStore(this).qualityCap)
    }

    /** While a take is open, the preview shows that take's quality on this camera. */
    private fun previewRecordingFrame(info: CameraInfo): FrameSize? {
        val quality = takeQuality
        if (quality != null && videoCapture != null) return frameForQuality(info, quality)
        return recordingSize(info)
    }

    /**
     * Size [quality] records on [info], including the selector's lower-then-higher fallback.
     * This is the frame the existing VideoCapture will write.
     */
    private fun frameForQuality(info: CameraInfo, quality: Quality): FrameSize? {
        val pairs = recordingQualities(info)
        if (pairs.isEmpty()) return null
        val ascending = listOf(Quality.SD, Quality.HD, Quality.FHD, Quality.UHD)
        val pick = when (quality) {
            Quality.HIGHEST -> ascending.asReversed().firstOrNull { q -> pairs.any { it.first == q } }
            Quality.LOWEST -> ascending.firstOrNull { q -> pairs.any { it.first == q } }
            else -> {
                val index = ascending.indexOf(quality)
                if (index < 0) {
                    null
                } else {
                    val lower = ascending.take(index).asReversed()
                    val higher = ascending.drop(index + 1)
                    (listOf(quality) + lower + higher).firstOrNull { q -> pairs.any { it.first == q } }
                }
            }
        }
        return pairs.firstOrNull { it.first == pick }?.second
    }

    private fun qualitySelector(info: CameraInfo, cap: FrameSize?): QualitySelector {
        val pairs = recordingQualities(info)
        if (pairs.isEmpty()) {
            takeQuality = Quality.HIGHEST
            return QualitySelector.from(Quality.HIGHEST)
        }
        val chosen = selectRecordingSize(pairs.map { it.second }, cap)
        val quality = pairs.first { it.second == chosen }.first
        takeQuality = quality
        return QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality))
    }

    /** Names the take. The Gallery row is inserted later, only after a non-empty file exists. */
    private fun createPending() {
        displayName = "CameraCast-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".mp4"
        pendingUri = null
    }

    private fun writeStore(file: File, uri: android.net.Uri?, name: String?): android.net.Uri? {
        if (!file.isFile || file.length() <= 0L) {
            Log.e(TAG, "writeStore empty")
            return null
        }
        var created: android.net.Uri? = uri
        try {
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                } ?: return null
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(uri, values, null, null)
                }
                return uri
            }
            val title = name ?: file.name
            if (Build.VERSION.SDK_INT <= 28) {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "Camera Cast",
                )
                if (!dir.exists() && !dir.mkdirs()) return null
                val dest = File(dir, title)
                file.copyTo(dest, overwrite = true)
                android.media.MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), arrayOf("video/mp4"), null)
                return android.net.Uri.fromFile(dest)
            }
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, title)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Camera Cast")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            created = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (created == null) {
                Log.e(TAG, "writeStore insert failed")
                return null
            }
            contentResolver.openOutputStream(created)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: run {
                abandon(created)
                return null
            }
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            contentResolver.update(created, done, null, null)
            return created
        } catch (e: Exception) {
            Log.e(TAG, "writeStore ${e.message}")
            abandon(created)
            return null
        }
    }

    private fun abandon(uri: android.net.Uri?) {
        if (uri == null) return
        try {
            contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }

    private fun lowStorage(): Boolean = freeBytes() < 200L * 1024L * 1024L

    private fun freeBytes(): Long {
        val paths = listOfNotNull(getExternalFilesDir(Environment.DIRECTORY_MOVIES), cacheDir)
        return paths.minOf { path ->
            try {
                StatFs(path.absolutePath).availableBytes
            } catch (_: Exception) {
                Long.MAX_VALUE
            }
        }
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun cameraPermitted(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun writeStorageGranted(): Boolean {
        if (Build.VERSION.SDK_INT > 28) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun cameraFaultFor(code: Int): CameraOpenFault? = when (code) {
        CameraState.ERROR_CAMERA_DISABLED -> CameraOpenFault.Administrator
        CameraState.ERROR_CAMERA_REMOVED -> CameraOpenFault.NoCamera
        CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> CameraOpenFault.InUse
        CameraState.ERROR_CAMERA_FATAL_ERROR, CameraState.ERROR_STREAM_CONFIG -> CameraOpenFault.CouldNotOpen
        else -> null
    }

    private fun publish() {
        listener?.invoke(snapshot())
    }

    private fun mainExecutor() = main

    /**
     * Camera type only when the camera permission is granted. Microphone type only
     * while this take records audio and the microphone permission is granted.
     * Without the camera permission the service stops and never calls startForeground.
     */
    private fun startInForeground() {
        if (!cameraPermitted()) {
            stopSelf()
            return
        }
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTE_ID, notification, fgType())
        } else {
            startForeground(NOTE_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundNow() {
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else stopForeground(true)
        } catch (_: Exception) {
        }
    }

    private fun updateForegroundType() {
        if (Build.VERSION.SDK_INT >= 34) startInForeground() else updateNotification()
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTE_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = message ?: when (phase) {
            Phase.Recording -> S("Recording.")
            Phase.Paused -> S("Recording is paused.")
            Phase.Finalizing -> S("Saving the recording.")
            else -> S("Preview.")
        }
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(S("Camera Cast"))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing)
            .setOnlyAlertOnce(true)
        if (phase == Phase.Recording) {
            builder.addAction(android.R.drawable.ic_media_pause, S("Pause"), serviceIntent(ACTION_PAUSE, 2))
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, S("Stop"), serviceIntent(ACTION_STOP, 3))
        } else if (phase == Phase.Paused) {
            builder.addAction(android.R.drawable.ic_media_play, S("Resume"), serviceIntent(ACTION_RESUME, 4))
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, S("Stop"), serviceIntent(ACTION_STOP, 3))
        }
        return builder.build()
    }

    private fun serviceIntent(action: String, request: Int): PendingIntent {
        val intent = Intent(this, SessionService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            request,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, S("Camera Cast"), NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(channel)
    }

    private fun fgType(): Int {
        var type = 0
        if (cameraPermitted()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (recordAudio && hasMic()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        return type
    }

    private fun selector(info: CameraInfo): CameraSelector {
        val front = facingOf(info) == CameraSelector.LENS_FACING_FRONT
        val intrinsic = info.intrinsicZoomRatio
        return CameraSelector.Builder().addCameraFilter { cameras ->
            val hit = cameras.filter { matches(it, front, intrinsic) }
            if (hit.isEmpty()) cameras else listOf(hit.first())
        }.build()
    }

    private fun matches(info: CameraInfo, front: Boolean, intrinsic: Float): Boolean {
        val isFront = facingOf(info) == CameraSelector.LENS_FACING_FRONT
        if (isFront != front) return false
        if (front) return true
        return abs(info.intrinsicZoomRatio - intrinsic) < 0.05f
    }

    private fun facingOf(info: CameraInfo): Int = try {
        info.lensFacing
    } catch (_: Exception) {
        CameraSelector.LENS_FACING_UNKNOWN
    }

    private fun beginMark(startedElapsed: Long) {
        finishMark()
        val pcm = Chirp.markPcm()
        val track = try {
            buildMarkTrack(pcm)
        } catch (_: Exception) {
            null
        }
        raiseVolumeForMark()
        markOffsetMs = (SystemClock.elapsedRealtime() - startedElapsed).coerceAtLeast(0L)
        markWallClockMs = System.currentTimeMillis()
        if (track != null) {
            markTrack = track
            try {
                track.play()
            } catch (_: Exception) {
                markTrack = null
                try {
                    track.release()
                } catch (_: Exception) {
                }
            }
        }
        syncFlash?.invoke(Chirp.SWEEP_MS.toLong())
        pulseTorch()
        val markMs = pcm.size * 1000L / Chirp.SAMPLE_RATE
        handler.postDelayed(endMark, markMs + 200L)
    }

    private fun buildMarkTrack(pcm: ShortArray): AudioTrack? {
        val bytes = pcm.size * 2
        if (bytes <= 0) return null
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(Chirp.SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        val written = track.write(pcm, 0, pcm.size)
        if (written != pcm.size) {
            track.release()
            return null
        }
        preferPhoneSpeaker(track)
        return track
    }

    private fun preferPhoneSpeaker(track: AudioTrack) {
        val manager = getSystemService(AudioManager::class.java) ?: return
        val speaker = try {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        } catch (_: Exception) {
            null
        } ?: return
        try {
            track.setPreferredDevice(speaker)
        } catch (_: Exception) {
        }
    }

    private fun raiseVolumeForMark() {
        if (!volumeBump) return
        val manager = getSystemService(AudioManager::class.java) ?: return
        try {
            val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return
            val current = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (current.toLong() * 100L >= max.toLong() * 70L) return
            val target = ((max.toLong() * 70L) + 99L) / 100L
            val level = target.toInt().coerceIn(0, max)
            if (level == current) return
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
            restoreVolume = current
        } catch (_: Exception) {
        }
    }

    private fun finishMark() {
        handler.removeCallbacks(endMark)
        handler.removeCallbacks(endTorch)
        val track = markTrack
        markTrack = null
        if (track != null) {
            try {
                track.stop()
            } catch (_: Exception) {
            }
            try {
                track.release()
            } catch (_: Exception) {
            }
        }
        if (torchPulsed) {
            torchPulsed = false
            setTorch(false)
        }
        val previous = restoreVolume
        restoreVolume = null
        if (previous != null) {
            try {
                getSystemService(AudioManager::class.java)
                    ?.setStreamVolume(AudioManager.STREAM_MUSIC, previous, 0)
            } catch (_: Exception) {
            }
        }
    }

    private fun pulseTorch() {
        if (!setTorch(true)) return
        torchPulsed = true
        handler.postDelayed(endTorch, Chirp.SWEEP_MS.toLong())
    }

    private fun setTorch(on: Boolean): Boolean {
        val cam = camera ?: return false
        return try {
            if (!cam.cameraInfo.hasFlashUnit()) return false
            cam.cameraControl.enableTorch(on)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun writeSidecar(
        video: android.net.Uri,
        movieName: String,
        offset: Long,
        wall: Long,
        micRecorded: Boolean,
        digitalMark: Boolean,
    ) {
        val name = sidecarName(movieName)
        val body = sidecarBody(video, movieName, offset, wall, micRecorded, digitalMark)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val uri = insertSidecar(name)
                if (uri != null) {
                    val wrote = writeText(uri, body)
                    val published = wrote && publishPending(uri)
                    if (published) {
                        Log.i(TAG, "sidecar beside the movie")
                        return
                    }
                    Log.e(TAG, "writeSidecar insert failed")
                    abandon(uri)
                } else {
                    Log.e(TAG, "writeSidecar insert failed")
                }
            }
            if (writeAppSpecific(name, body)) {
                Log.i(TAG, "sidecar in app-specific storage")
            } else {
                Log.e(TAG, "writeSidecar failed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "writeSidecar ${e.message}")
        }
    }

    private fun sidecarName(movieName: String): String {
        val dot = movieName.lastIndexOf('.')
        val stem = if (dot > 0) movieName.substring(0, dot) else movieName
        return "$stem.json"
    }

    private fun sidecarBody(
        video: android.net.Uri,
        movieName: String,
        offset: Long,
        wall: Long,
        micRecorded: Boolean,
        digitalMark: Boolean,
    ): String {
        val json = JSONObject()
        json.put("video", video.toString())
        json.put("displayName", movieName)
        json.put("versionName", apkVersionName())
        json.put("markOffsetMs", offset)
        json.put("wallClockMs", wall)
        json.put("micRecorded", micRecorded)
        json.put("digitalMark", digitalMark)
        return json.toString()
    }

    private fun apkVersionName(): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            info.versionName ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun insertSidecar(name: String): android.net.Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Camera Cast")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return try {
            contentResolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        } catch (e: Exception) {
            Log.e(TAG, "writeSidecar ${e.message}")
            null
        }
    }

    private fun writeText(uri: android.net.Uri, body: String): Boolean {
        return try {
            val stream = contentResolver.openOutputStream(uri) ?: return false
            stream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            true
        } catch (e: Exception) {
            Log.e(TAG, "writeSidecar ${e.message}")
            false
        }
    }

    private fun publishPending(uri: android.net.Uri): Boolean {
        if (Build.VERSION.SDK_INT < 29) return true
        return try {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            contentResolver.update(uri, values, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    private fun writeAppSpecific(name: String, body: String): Boolean {
        val root = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        val dir = File(root, "Camera Cast")
        if (!dir.exists() && !dir.mkdirs()) return false
        val dest = File(dir, name)
        return try {
            dest.writeText(body, Charsets.UTF_8)
            true
        } catch (e: Exception) {
            Log.e(TAG, "writeSidecar ${e.message}")
            dest.delete()
            false
        }
    }

    companion object {
        private const val TAG = "CameraCast"
        const val ACTION_PAUSE = "com.davidlang.cameracast.PAUSE"
        const val ACTION_RESUME = "com.davidlang.cameracast.RESUME"
        const val ACTION_STOP = "com.davidlang.cameracast.STOP"
        private const val CHANNEL = "session"
        private const val NOTE_ID = 42

        fun start(context: Context) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return
            val intent = Intent(context, SessionService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "start ${e.message}")
            }
        }
    }
}
