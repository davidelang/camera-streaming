package com.davidlang.cameracast

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.util.Log
import android.util.Size
import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

enum class Phase { Idle, Preview, Recording, Paused, Finalizing }

data class LensChoice(
    val front: Boolean,
    val intrinsic: Float,
    val label: String,
    val id: String = "",
    val focalMm: Float? = null,
    val physicalIds: List<String> = emptyList(),
)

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
    val showingTake: Boolean,
    val activeId: String = "",
    val openableIds: Set<String> = emptySet(),
    val described: List<LensChoice> = emptyList(),
    val directPreview: Boolean = false,
    val directEpoch: Int = 0,
    val usbCameras: List<UsbCameraChoice> = emptyList(),
    val usbPreview: Boolean = false,
    val thermal: Boolean = false,
)

/**
 * Owns the camera and the file. A take is written in place. Its end is one value:
 * pause, switch, or finish. Aiming stays on CameraX at preview size.
 */
@OptIn(ExperimentalCamera2Interop::class)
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
    private var camera: Camera? = null
    private var active: CameraInfo? = null
    private var pendingSurface: Preview.SurfaceProvider? = null
    private var previewLimit: FrameSize? = null
    private var rotation = Surface.ROTATION_0
    private var phase = Phase.Idle
    @Volatile private var take: TakeRecorder? = null
    private var fan: FrameFan? = null
    private var camera2: Camera2Session? = null
    private var usingCamera2 = false
    private var directId: String = ""
    private var directFront = false
    private var directIntrinsic = 1f
    private var directFrame: FrameSize? = null
    private var directCameraSize: FrameSize? = null
    private var directSurface: Surface? = null
    private var directViewW = 0
    private var directViewH = 0
    private var directEpoch = 0
    private var usbId: String = ""
    private var usbMode: UsbMode? = null
    private var usbFrame: FrameSize? = null
    private var usbThermal = false
    private var thermalWidth = 0
    private var thermalHeight = 0
    private val usb = UsbCapture(this)
    private var usbListed: List<UsbCameraChoice> = emptyList()
    private var usbStreamStartedMs = 0L
    private var usbRecoveries = 0
    private var usbWarmupMs = 0L
    private var usbMuxStarting = false
    @Volatile private var takeLive = false
    @Volatile private var openingTake = false
    private var partEnd: TakeEnd? = null
    private var holdStartNs = 0L
    private var takeSize: FrameSize? = null
    private var takeFps = 30
    private var sensorOrientation = 0
    private var sensorKnown = false
    private var onScreenFrame: FrameSize? = null
    private var startDisplayDegrees = 0
    private var recordAudio = false
    private var snapRecord = false
    private var snapPhone = false
    private var snapExplicit = ""
    private var snapMulti = false
    private var snapExtras = emptyList<String>()
    private val skippedMicNames = ArrayList<String>()
    private var movieMicFellBack = false
    private var volumeBump = true
    private var markOffsetMs = 0L
    private var markWallClockMs = 0L
    private var restoreVolume: Int? = null
    private var markTrack: AudioTrack? = null
    private val hdmiPlayer by lazy { HdmiMicPlayer(this) }
    private val hdmiLock = Any()
    private var hdmiShowing = false
    private var hdmiMicLive = false
    private var airPlay: AirPlayLink? = null
    private var airPlayLive = false
    private var airPlayId = ""
    private var dlna: DlnaLink? = null
    private var dlnaLive = false
    private var dlnaId = ""
    private var dlnaRenderer: DetectedDlna? = null
    private var airPlayAnalysis: ImageAnalysis? = null
    @Volatile private var airPlayLatest: Bitmap? = null
    @Volatile private var airPlayPhoneCopyFromActivity = false
    private var airPlayPreviewTexture: SurfaceTexture? = null
    private var airPlayPreviewSurface: Surface? = null
    private val airPlayPump = object : Runnable {
        override fun run() {
            if (!remoteFramesWanted()) return
            pumpAirPlayFrame()
            handler.postDelayed(this, 33L)
        }
    }
    var airPlayPin: ((String, (String?) -> Unit) -> Unit)? = null
    var airPlayPassword: ((String, (String?) -> Unit) -> Unit)? = null
    var airPlayFailed: (() -> Unit)? = null
    var airPlayStarted: (() -> Unit)? = null
    var dlnaFailed: (() -> Unit)? = null
    var dlnaStarted: (() -> Unit)? = null
    private var torchPulsed = false
    private var switching = false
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
    private var applyingZoom = false
    private var zoomRetries = 0
    private var linearZoom = 0f
    private var requestedZoom: Float? = null
    private var takeFix: Pair<Double, Double>? = null
    private var takeWallMs = 0L
    private var takeStamp = ""
    private var phoneSink: PreviewSink? = null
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
            val open = take
            if (open != null && takeLive) open.rollForLimit()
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
        noteInterruptedTake()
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
        handler.post(usbPoll)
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
            refreshUsbDevices()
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
        if (!keepsRunning() && !airPlayLive && !dlnaLive) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(storageTick)
        handler.removeCallbacks(usbPoll)
        handler.removeCallbacks(usbStall)
        usb.close()
        synchronized(hdmiLock) {
            hdmiPlayer.stop()
            hdmiMicLive = false
        }
        stopAirPlay()
        stopDlna()
        finishMark()
        if (accepted && (phase == Phase.Recording || phase == Phase.Paused || openingTake)) {
            SettingsStore(this).takeInterrupted = true
            try {
                take?.abort()
            } catch (_: Exception) {
            }
            take = null
        }
        releaseFan()
        releaseCamera2()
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

    fun noteHdmiOutput(showing: Boolean) {
        synchronized(hdmiLock) {
            hdmiShowing = showing
            refreshHdmiMicrophoneLocked()
        }
    }

    fun refreshHdmiMicrophone() {
        synchronized(hdmiLock) {
            refreshHdmiMicrophoneLocked()
        }
    }

    fun airPlayShowing(): Boolean = airPlayLive

    fun airPlayReceiverId(): String = airPlayId

    fun airPlayActive(): Boolean = airPlayLive || airPlayId.isNotEmpty()

    fun dlnaShowing(): Boolean = dlnaLive

    fun dlnaReceiverId(): String = dlnaId

    fun dlnaActive(): Boolean = dlnaLive || dlnaId.isNotEmpty()

    fun noteAirPlayPhoneCopy(fromActivity: Boolean) {
        airPlayPhoneCopyFromActivity = fromActivity
    }

    /** Keeps a CameraX preview surface after the activity is gone so AirPlay still gets frames. */
    fun holdAirPlayPreview() {
        if (!remoteFramesWanted()) return
        if (fan != null || usbId.isNotEmpty() || directId.isNotEmpty()) return
        val texture = airPlayPreviewTexture ?: SurfaceTexture(false).also {
            it.setDefaultBufferSize(1280, 720)
            airPlayPreviewTexture = it
        }
        val surface = airPlayPreviewSurface ?: Surface(texture).also { airPlayPreviewSurface = it }
        pendingSurface = Preview.SurfaceProvider { request ->
            request.provideSurface(surface, mainExecutor()) { }
        }
        val info = active ?: return
        if (previewUse == null) previewUse = buildPreview()
        previewUse?.setSurfaceProvider(pendingSurface)
        bind(info, withVideo = false)
    }

    fun startAirPlay(receiver: com.henry.kite.airplay.discovery.AirPlayReceiver, width: Int, height: Int) {
        if (!airPlaySenderAvailable(android.os.Build.VERSION.SDK_INT)) return
        stopDlna()
        val link = airPlay ?: AirPlayLink(this).also { airPlay = it }
        airPlayId = airPlayReceiverId(receiver)
        link.onPin = airPlayPin
        link.onPassword = airPlayPassword
        link.onFailed = {
            airPlayLive = false
            airPlayId = ""
            stopAirPlayFrames()
            releaseAirPlayPreviewHold()
            noteOutput(hdmiShowing)
            refreshHdmiMicrophone()
            airPlayFailed?.invoke()
        }
        link.onLive = {
            airPlayLive = true
            noteOutput(true)
            updateForegroundType()
            refreshHdmiMicrophone()
            startAirPlayFrames(width, height)
            airPlayStarted?.invoke()
        }
        val store = SettingsStore(this)
        val movie = resolveMovieMic(store.movieMic, usbId.isNotEmpty() && usb.audioLayout() != null, inputMics(this))
        link.start(receiver, width, height, store.recordAudio, movie.deviceId)
        startAirPlayFrames(width, height)
    }

    fun offerAirPlayFrame(bitmap: android.graphics.Bitmap) {
        airPlay?.offer(bitmap)
    }

    fun refreshAirPlayAudio() {
        synchronized(hdmiLock) {
            syncAirPlayAudioLocked()
        }
        updateForegroundType()
    }

    fun stopAirPlay() {
        airPlayLive = false
        airPlayId = ""
        airPlayPhoneCopyFromActivity = false
        if (!dlnaActive()) stopAirPlayFrames()
        airPlay?.stop()
        if (!dlnaActive()) releaseAirPlayPreviewHold()
        noteOutput(hdmiShowing || dlnaLive)
        refreshHdmiMicrophone()
        updateForegroundType()
    }

    fun startDlna(renderer: DetectedDlna, width: Int, height: Int) {
        stopAirPlay()
        val link = dlna ?: DlnaLink(this).also { dlna = it }
        dlnaId = renderer.id
        dlnaRenderer = renderer
        link.onFailed = {
            dlnaLive = false
            dlnaId = ""
            dlnaRenderer = null
            if (!airPlayActive()) stopAirPlayFrames()
            if (!airPlayActive()) releaseAirPlayPreviewHold()
            noteOutput(hdmiShowing)
            refreshHdmiMicrophone()
            dlnaFailed?.invoke()
        }
        link.onLive = {
            dlnaLive = true
            noteOutput(true)
            updateForegroundType()
            refreshHdmiMicrophone()
            startAirPlayFrames(width, height)
            dlnaStarted?.invoke()
        }
        val store = SettingsStore(this)
        val movie = resolveMovieMic(store.movieMic, usbId.isNotEmpty() && usb.audioLayout() != null, inputMics(this))
        link.start(renderer, width, height, store.recordAudio, movie.deviceId)
        startAirPlayFrames(width, height)
    }

    fun offerDlnaFrame(bitmap: android.graphics.Bitmap) {
        dlna?.offer(bitmap)
    }

    fun refreshDlnaAudio() {
        synchronized(hdmiLock) {
            syncDlnaAudioLocked()
        }
        updateForegroundType()
    }

    fun stopDlna() {
        dlnaLive = false
        dlnaId = ""
        dlnaRenderer = null
        if (!airPlayActive()) stopAirPlayFrames()
        dlna?.stop()
        if (!airPlayActive()) releaseAirPlayPreviewHold()
        noteOutput(hdmiShowing || airPlayLive)
        refreshHdmiMicrophone()
        updateForegroundType()
    }

    private fun releaseAirPlayPreviewHold() {
        try {
            airPlayPreviewSurface?.release()
        } catch (_: Exception) {
        }
        airPlayPreviewSurface = null
        try {
            airPlayPreviewTexture?.release()
        } catch (_: Exception) {
        }
        airPlayPreviewTexture = null
    }

    private fun airPlayTap(): ((ShortArray, Int, Int) -> Unit)? {
        if (!airPlayLive && !dlnaLive) return null
        return { frame, sampleRate, channelCount ->
            airPlay?.offerPcm(frame, sampleRate, channelCount)
            dlna?.offerPcm(frame, sampleRate, channelCount)
        }
    }

    private fun remoteFramesWanted(): Boolean =
        airPlayLive || airPlayId.isNotEmpty() || dlnaLive || dlnaId.isNotEmpty()

    private fun refreshHdmiMicrophoneLocked() {
        val store = SettingsStore(this)
        val takeAssigned = take != null
        val takeHoldsMic = hdmiTakeHoldsMic(openingTake, takeLive, takeAssigned)
        val usbOpen = usbId.isNotEmpty() && usb.audioLayout() != null
        val movie = resolveMovieMic(
            hdmiMovieMicId(takeHoldsMic, store.movieMic, snapExplicit),
            usbOpen,
            inputMics(this),
        )
        val allowed = hdmiMicrophoneOn(hdmiShowing, store.recordAudio) &&
            (movie.usb || hasMic())
        val recording = takeAssigned &&
            (phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing || openingTake)
        val layout = usb.audioLayout()
        val openTake = take
        val takeFormat = hdmiTakeTapFormat(
            usbOpen,
            openTake?.audioRate() ?: Chirp.SAMPLE_RATE,
            openTake?.audioChannelCount() ?: 1,
        )
        val plan = hdmiMicPlan(
            allowed = allowed,
            openingTake = openingTake,
            takeAssigned = takeAssigned,
            recording = recording,
            movieUsb = movie.usb,
            takeRate = takeFormat.rate,
            takeChannels = takeFormat.channels,
            usbRate = layout?.sampleRate ?: Chirp.SAMPLE_RATE,
            usbChannels = layout?.channels ?: 1,
        )
        if (plan.mode == HdmiMicMode.Silent || plan.mode == HdmiMicMode.HoldForTake) {
            val wasLive = hdmiMicLive
            take?.pcmTap = airPlayTap()
            hdmiMicLive = false
            hdmiPlayer.stop()
            if (phase == Phase.Preview && usbId.isNotEmpty() && take == null) usb.onPcm = null
            if (wasLive) updateForegroundType()
            syncAirPlayAudioLocked()
            syncDlnaAudioLocked()
            return
        }
        val tap = plan.mode == HdmiMicMode.TakeTap || plan.mode == HdmiMicMode.UsbPreview
        take?.pcmTap = { frame, sampleRate, channelCount ->
            hdmiPlayer.offer(frame, sampleRate, channelCount)
            airPlay?.offerPcm(frame, sampleRate, channelCount)
            dlna?.offerPcm(frame, sampleRate, channelCount)
        }
        val wasLive = hdmiMicLive
        hdmiMicLive = true
        hdmiPlayer.start(movie.deviceId, movie.usb, plan.rate, plan.channels, tap)
        if (plan.mode == HdmiMicMode.UsbPreview && usbId.isNotEmpty()) {
            usb.onPcm = { frame ->
                hdmiPlayer.offer(frame, plan.rate, plan.channels)
                airPlay?.offerPcm(frame, plan.rate, plan.channels)
                dlna?.offerPcm(frame, plan.rate, plan.channels)
            }
        }
        if (!wasLive) updateForegroundType()
        syncAirPlayAudioLocked()
        syncDlnaAudioLocked()
    }

    private fun syncAirPlayAudioLocked() {
        val store = SettingsStore(this)
        val takeHoldsMic = hdmiTakeHoldsMic(openingTake, takeLive, take != null)
        val usbOpen = usbId.isNotEmpty() && usb.audioLayout() != null
        val movie = resolveMovieMic(
            hdmiMovieMicId(takeHoldsMic, store.movieMic, snapExplicit),
            usbOpen,
            inputMics(this),
        )
        val on = airPlayMicrophoneOn(airPlayLive, store.recordAudio) && (movie.usb || hasMic())
        val captureOwn = airPlayCaptureOwn(on, openingTake, take != null, movie.usb)
        airPlay?.setMicrophone(on, movie.deviceId, captureOwn)
        if (on && movie.usb && take == null && !openingTake && phase == Phase.Preview && usbId.isNotEmpty()) {
            val layout = usb.audioLayout()
            if (!hdmiShowing) {
                usb.onPcm = { frame ->
                    if (layout != null) airPlay?.offerPcm(frame, layout.sampleRate, layout.channels)
                }
            }
        }
    }

    private fun syncDlnaAudioLocked() {
        val store = SettingsStore(this)
        val takeHoldsMic = hdmiTakeHoldsMic(openingTake, takeLive, take != null)
        val usbOpen = usbId.isNotEmpty() && usb.audioLayout() != null
        val movie = resolveMovieMic(
            hdmiMovieMicId(takeHoldsMic, store.movieMic, snapExplicit),
            usbOpen,
            inputMics(this),
        )
        val on = dlnaMicrophoneOn(dlnaLive || dlnaId.isNotEmpty(), store.recordAudio) && (movie.usb || hasMic())
        val captureOwn = dlnaCaptureOwn(on, openingTake, take != null, movie.usb)
        dlna?.setMicrophone(on, movie.deviceId, captureOwn)
        if (on && movie.usb && take == null && !openingTake && phase == Phase.Preview && usbId.isNotEmpty()) {
            val layout = usb.audioLayout()
            if (!hdmiShowing) {
                usb.onPcm = { frame ->
                    if (layout != null) dlna?.offerPcm(frame, layout.sampleRate, layout.channels)
                }
            }
        }
    }

    private fun bindPreviewUseCases(
        cameraProvider: ProcessCameraProvider,
        info: CameraInfo,
        preview: Preview,
    ): Camera? {
        val analysis = if (remoteFramesWanted()) ensureAirPlayAnalysis() else null
        return try {
            if (analysis != null) {
                cameraProvider.bindToLifecycle(this, selector(info), preview, analysis)
            } else {
                cameraProvider.bindToLifecycle(this, selector(info), preview)
            }
        } catch (e: Exception) {
            if (analysis == null) throw e
            clearAirPlayAnalysis()
            cameraProvider.bindToLifecycle(this, selector(info), preview)
        }
    }

    private fun ensureAirPlayAnalysis(): ImageAnalysis {
        val existing = airPlayAnalysis
        if (existing != null) return existing
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(io) { image -> offerAnalysisFrame(image) }
        airPlayAnalysis = analysis
        return analysis
    }

    private fun offerAnalysisFrame(image: ImageProxy) {
        try {
            val bitmap = image.toBitmap()
            val previous = airPlayLatest
            airPlayLatest = bitmap
            if (previous != null && previous !== bitmap && !previous.isRecycled) previous.recycle()
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    private fun clearAirPlayAnalysis() {
        try {
            airPlayAnalysis?.clearAnalyzer()
        } catch (_: Exception) {
        }
        airPlayAnalysis = null
    }

    private fun startAirPlayFrames(width: Int, height: Int) {
        val draw = fan
        if (draw != null) {
            clearAirPlayAnalysis()
            draw.attachCopy(width, height)
        } else {
            val info = active
            if (info != null && previewUse != null && camera != null && airPlayAnalysis == null) {
                bind(info, withVideo = false)
            }
        }
        handler.removeCallbacks(airPlayPump)
        handler.post(airPlayPump)
    }

    private fun stopAirPlayFrames() {
        handler.removeCallbacks(airPlayPump)
        try {
            fan?.detachCopy()
        } catch (_: Exception) {
        }
        val hadAnalysis = airPlayAnalysis != null
        clearAirPlayAnalysis()
        val latest = airPlayLatest
        airPlayLatest = null
        if (latest != null && !latest.isRecycled) latest.recycle()
        val info = active
        if (hadAnalysis && fan == null && info != null && previewUse != null && camera != null) {
            bind(info, withVideo = false)
        }
    }

    private fun pumpAirPlayFrame() {
        if (airPlayPhoneCopyFromActivity) return
        val draw = fan
        val bitmap = if (draw != null) {
            draw.copyLatest()
        } else {
            airPlayLatest
        } ?: return
        airPlay?.offer(bitmap)
        dlna?.offer(bitmap)
        if (draw != null && !bitmap.isRecycled) bitmap.recycle()
    }

    /** Closes the HDMI preview capture so the movie can open the same microphone. */
    private fun releaseHdmiPreviewCapture() {
        synchronized(hdmiLock) {
            hdmiPlayer.stop()
            hdmiMicLive = false
        }
    }

    /** Stops AirPlay own-capture so the movie can open the same microphone. */
    private fun releaseAirPlayPreviewCapture() {
        refreshAirPlayAudio()
        refreshDlnaAudio()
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
        directSurface = null
        directCameraSize = null
        directEpoch += 1
        releaseCamera2()
        releaseFan()
        usingCamera2 = false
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
        if (directId.isNotEmpty() && active == null) {
            retargetDirectPreview()
            return
        }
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
        if (directId.isNotEmpty() && active == null) {
            retargetDirectPreview()
            return
        }
        val info = active ?: return
        if (pendingSurface == null || provider == null) return
        replacePreview(info)
    }

    fun ensurePreview(surface: Preview.SurfaceProvider, rotation: Int) {
        if (usbId.isNotEmpty()) return
        pendingSurface = surface
        this.rotation = rotation
        if (takeLive || openingTake) {
            attachPhoneSink(phoneSink)
            return
        }
        if (directId.isNotEmpty()) return
        val infos = provider?.availableCameraInfos ?: return
        if (infos.isEmpty()) {
            blockCamera(CameraOpenFault.NoCamera)
            return
        }
        if (camera == null || phase == Phase.Idle) {
            if (restoreUnreported(infos)) return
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
        val degrees = displayDegrees(rotation)
        if (usbId.isNotEmpty() && active == null && !takeLive && !openingTake) {
            fan?.setTurns(0, 0)
            return
        }
        if (directId.isNotEmpty() && active == null && !takeLive && !openingTake) {
            val turns = videoQuarterTurns(sensorOrientation, degrees, directFront)
            fan?.setTurns(turns, 0)
            return
        }
        if (takeLive || openingTake) {
            val front = active != null && facingOf(active!!) == CameraSelector.LENS_FACING_FRONT
            val previewTurns = videoQuarterTurns(sensorOrientation, degrees, front)
            if (takeLive && rotationNeedsNewPart(startDisplayDegrees, degrees)) {
                val info = active
                val size = takeSize
                if (usbId.isNotEmpty() && size != null) {
                    fan?.setTurns(previewTurns, 0)
                    startDisplayDegrees = degrees
                    take?.rollForOrientation(specForUsb(size))
                    return
                }
                if (info != null && size != null) {
                    fan?.setTurns(previewTurns, 0)
                    startDisplayDegrees = degrees
                    take?.rollForOrientation(specFor(info, size))
                    return
                }
            }
            fan?.setTurns(previewTurns, encoderExtraTurns(startDisplayDegrees, degrees))
            return
        }
        previewUse?.setTargetRotation(rotation)
    }

    fun attachPhoneSink(sink: PreviewSink?) {
        phoneSink = sink
        val draw = fan ?: return
        if (sink == null) {
            draw.detachPreview()
            return
        }
        val size = takeSize
        val capped = if (size == null) null else cappedRecordingBox(size, previewLimit)
        val shown = if (capped == null || capped.width >= sink.width) {
            sink
        } else {
            PreviewSink(sink.surface, capped.width, capped.height)
        }
        draw.attachPreview(shown)
    }

    fun writingFrames(): Boolean = phase == Phase.Recording && takeLive

    fun startRecording() {
        if (openingTake || takeLive) return
        if (phase != Phase.Preview) return
        if (storageDeniesRecording(Build.VERSION.SDK_INT, writeStorageGranted())) return
        val direct = directId.isNotEmpty() && active == null
        val usbOpen = usbId.isNotEmpty() && active == null
        val info = active
        if (!direct && !usbOpen && info == null) return
        val size = when {
            usbOpen -> usbFrame
            direct -> directRecordingSize(directId)
            else -> recordingSize(info!!)
        } ?: run {
            message = S("The camera could not be opened.")
            publish()
            return
        }
        val store = SettingsStore(this)
        store.refreshMemory(appVersion(), Build.FINGERPRINT)
        if (freeBytes() < storageFloorBytes(autoVideoBitrate(size.width, size.height, 30))) {
            message = S("Storage is too low to record.")
            publish()
            updateNotification()
            return
        }
        warned15 = false
        warned5 = false
        cameraClosed = false
        saveFailed = false
        partEnd = null
        val mic = hasMic()
        val usbSound = usbOpen && usb.audioLayout() != null
        snapshotMics(store, mic)
        val route = audioRoute(usbSound)
        recordAudio = route.usesPhoneMic
        movieMicFellBack = route.fallback
        skippedMicNames.clear()
        skippedMicNames.addAll(route.skipped)
        if (message == saveFailureSentence()) message = null
        when {
            store.recordAudio && !mic && !route.usbAudio && !store.micWarned -> {
                store.micWarned = true
                message = S("Recording without microphone audio.")
            }
            route.fallback || route.skipped.isNotEmpty() -> showMicStatus()
            usbOpen && !usbSound && store.recordAudio && mic && store.movieMic.isEmpty() -> {
                message = S("The phone microphone is being used.")
            }
            usbOpen && !usbSound && store.movieMic.isEmpty() -> {
                message = S("The USB camera has no audio.")
            }
        }
        volumeBump = store.volumeBump
        takeSize = size
        takeWallMs = System.currentTimeMillis()
        takeStamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date(takeWallMs))
        takeFix = readFix(store)
        if (direct || usbOpen) {
            generation += 1
            if (usbOpen) usb.stopStream()
            releaseFan()
            releaseCamera2()
            usingCamera2 = false
        }
        openingTake = true
        rememberSensor(when {
            usbOpen -> ""
            direct -> directId
            else -> cameraId(info!!)
        })
        phase = Phase.Recording
        updateForegroundType()
        publish()
        updateNotification()
        val draw = FrameFan()
        fan = draw
        if (!draw.start()) {
            failOpen()
            return
        }
        if (remoteFramesWanted()) startAirPlayFrames(size.width, size.height)
        val id = if (direct) directId else if (usbOpen) usbId else cameraId(info!!)
        val missed = store.misses().contains(missKey(id, size.width, size.height))
        if (usbOpen) openUsbRecording(size)
        else if (direct) openCamera2Direct(id, size)
        else if (captureDriver(missed) == CaptureDriver.Camera2) openCamera2(info!!, size)
        else openCameraX(info!!, size)
    }

    fun pause() {
        if (!writingFrames()) return
        partEnd = TakeEnd.Pause
        if (partEnd != TakeEnd.Pause) return
        holdStartNs = System.nanoTime()
        take?.holdForPause()
        phase = Phase.Paused
        publish()
        updateNotification()
    }

    fun resume() {
        if (phase != Phase.Paused) return
        val gapNs = PauseSpan.length(holdStartNs, System.nanoTime())
        val pauseUs = PauseSpan.blankTimestamps(0L, gapNs / 1000L).span
        partEnd = null
        take?.resumeAfterPause(pauseUs)
        phase = Phase.Recording
        publish()
        updateNotification()
    }

    fun stopRecording() {
        if (phase != Phase.Recording && phase != Phase.Paused) return
        if (phase == Phase.Finalizing) return
        partEnd = TakeEnd.Finish
        if (partEnd != TakeEnd.Finish) return
        handler.removeCallbacks(storageTick)
        if (openingTake && !takeLive) {
            openingTake = false
            val orphan = take
            take = null
            orphan?.abort()
            releaseTakeCamera()
            releaseFan()
            returnToPreview()
            return
        }
        phase = Phase.Finalizing
        publish()
        updateNotification()
        val activeTake = take
        if (activeTake == null) {
            returnToPreview()
            return
        }
        activeTake.finish { ok ->
            mainExecutor().execute {
                take = null
                releaseFan()
                releaseTakeCamera()
                if (!ok) {
                    saveFailed = true
                    message = saveFailureSentence()
                } else {
                    saveFailed = false
                    SettingsStore(this).takeInterrupted = false
                    SettingsStore(this).clearOpenParts()
                    if (message == saveFailureSentence()) message = null
                }
                returnToPreview()
            }
        }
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
        if (eachLens()) {
            val id = info?.let { cameraId(it) }.orEmpty()
            if (id.isNotEmpty()) selectCamera(id, breakSpan)
            return
        }
        leaveDirect()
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
        applySelection(info)
    }

    fun selectCamera(id: String, breakSpan: Boolean) {
        if (id.isEmpty()) return
        if (isUsbCameraId(id)) {
            enterUsb(id, breakSpan)
            return
        }
        if (usbId.isNotEmpty()) closeUsb(keepFan = takeLive || openingTake)
        val info = provider?.availableCameraInfos?.firstOrNull { cameraId(it) == id }
        if (info == null) {
            if (!eachLens() || !listedByManager(id)) return
            val choice = describedChoice(id) ?: return
            enterDirect(choice, breakSpan)
            return
        }
        leaveDirect()
        val current = active
        val same = current != null && cameraId(current) == id
        if (writingFrames() && !breakSpan && !same) return
        val store = SettingsStore(this)
        if (eachLens()) {
            store.selectedCameraId = id
        } else if (facingOf(info) == CameraSelector.LENS_FACING_FRONT) {
            store.preferFront = true
        } else {
            store.preferFront = false
            store.rearIntrinsic = info.intrinsicZoomRatio
        }
        if (same) {
            publish()
            return
        }
        applySelection(info)
    }

    private fun applySelection(info: CameraInfo, continueTake: Boolean = false) {
        val intoTake = continueTake || writingFrames() || (phase == Phase.Paused && takeLive)
        if (!intoTake) {
            active = info
            retargetPreview()
            bind(info, withVideo = false)
            publish()
            return
        }
        val nextSize = recordingSize(info) ?: return
        partEnd = TakeEnd.Switch
        if (partEnd != TakeEnd.Switch) return
        val previous = takeSize
        val spec = specFor(info, nextSize)
        val changed = audioFormatChanged(
            take?.audioRate() ?: Chirp.SAMPLE_RATE,
            take?.audioChannelCount() ?: 1,
            spec.pcmRate,
            spec.pcmChannels,
        )
        if (sameRecordingSize(previous, nextSize) && !changed) {
            take?.markSettings(spec)
            take?.beginReopen()
            rememberSensor(cameraId(info))
            publish()
            reopen(info, nextSize)
            return
        }
        take?.beginReopen()
        take?.rollForSize(spec)
        takeSize = nextSize
        rememberSensor(cameraId(info))
        publish()
        reopen(info, nextSize)
    }

    fun switchToward(longer: Boolean) {
        val info = active ?: return
        if (facingOf(info) != CameraSelector.LENS_FACING_BACK) return
        val store = SettingsStore(this)
        if (!crossesRearLenses(store.advancedCameras, store.rearLensesAsOne)) return
        val backs = provider?.availableCameraInfos.orEmpty()
            .filter { facingOf(it) == CameraSelector.LENS_FACING_BACK }
            .map { it.intrinsicZoomRatio }
        val next = nextRearIntrinsic(info.intrinsicZoomRatio, longer, backs, cross = true) ?: return
        selectLens(front = false, intrinsic = next, breakSpan = true)
    }

    fun setLinearZoom(linear: Float) {
        zoomRetries = 0
        val clamped = linear.coerceIn(0f, 1f)
        if (usbId.isNotEmpty() && active == null) {
            val (low, high) = usb.zoomRange()
            usb.setLinearZoom(clamped)
            minZoom = low
            maxZoom = high
            linearZoom = clamped
            zoomRatio = low + (high - low) * clamped
            rememberZoom(zoomRatio)
            publish()
            return
        }
        if (usingCamera2) {
            camera2?.setLinearZoom(clamped)
            zoomRatio = camera2?.zoomRatio() ?: zoomRatio
            linearZoom = camera2?.linearZoom() ?: clamped
            rememberZoom(zoomRatio)
            publish()
            return
        }
        val state = camera?.cameraInfo?.zoomState?.value
        if (state != null) {
            val ratio = ratioFromCropLinear(clamped, state.minZoomRatio, state.maxZoomRatio)
            zoomRatio = ratio
            linearZoom = clamped
            rememberZoom(ratio)
        }
        camera?.cameraControl?.setLinearZoom(clamped)
        publish()
    }

    fun setZoomRatio(ratio: Float) {
        if (usbId.isNotEmpty() && active == null) {
            val (low, high) = usb.zoomRange()
            val next = ratio.coerceIn(low, high)
            usb.setZoomRatio(next)
            minZoom = low
            maxZoom = high
            zoomRatio = next
            linearZoom = if (high <= low) 0f else (next - low) / (high - low)
            rememberZoom(next)
            publish()
            return
        }
        if (usingCamera2) {
            camera2?.setZoomRatio(ratio)
            zoomRatio = camera2?.zoomRatio() ?: ratio
            linearZoom = camera2?.linearZoom() ?: linearZoom
            rememberZoom(zoomRatio)
            publish()
            return
        }
        val state = camera?.cameraInfo?.zoomState?.value
        val next = if (state == null) ratio else ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        zoomRatio = next
        rememberZoom(next)
        camera?.cameraControl?.setZoomRatio(next)
        publish()
    }

    private fun eachLens(): Boolean {
        val store = SettingsStore(this)
        return eachLensSelected(store.advancedCameras, store.rearLensesAsOne)
    }

    private fun storedZoomFor(info: CameraInfo): Float {
        val store = SettingsStore(this)
        if (eachLens()) return store.zoomForCamera(cameraId(info))
        val front = facingOf(info) == CameraSelector.LENS_FACING_FRONT
        return store.zoomRatio(front)
    }

    /** The service is the only writer. A reopen does not store 1 over the saved ratio. */
    private fun rememberZoom(ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        if (usbId.isNotEmpty()) {
            SettingsStore(this).putZoomForCamera(usbId, ratio)
            return
        }
        requestedZoom = ratio
        val store = SettingsStore(this)
        if (directId.isNotEmpty() && active == null) {
            if (eachLens()) store.putZoomForCamera(directId, ratio)
            return
        }
        val info = active ?: return
        if (eachLens()) {
            store.putZoomForCamera(cameraId(info), ratio)
            return
        }
        val front = facingOf(info) == CameraSelector.LENS_FACING_FRONT
        store.putZoom(front, ratio)
    }

    private fun armStoredZoom(info: CameraInfo) {
        val want = storedZoomFor(info)
        requestedZoom = want
        zoomRatio = want
    }

    private fun applyStoredZoom(cam: Camera) {
        val want = requestedZoom ?: return
        val state = cam.cameraInfo.zoomState.value
        if (state != null && state.maxZoomRatio > state.minZoomRatio) {
            cam.cameraControl.setLinearZoom(cropLinearFromRatio(want, state.minZoomRatio, state.maxZoomRatio))
            return
        }
        cam.cameraControl.setZoomRatio(want)
    }

    private fun adoptZoom(state: ZoomState) {
        minZoom = state.minZoomRatio
        maxZoom = state.maxZoomRatio
        val want = requestedZoom
        if (want != null && !adoptReportedZoom(want, state.zoomRatio)) {
            zoomRatio = want
            linearZoom = if (usingCamera2) linearFromRatio(want, minZoom, maxZoom) else cropLinearFromRatio(want, minZoom, maxZoom)
            if (!usingCamera2 && !applyingZoom && zoomRetries < 2) {
                zoomRetries++
                applyingZoom = true
                try {
                    camera?.cameraControl?.setLinearZoom(linearZoom)
                } finally {
                    applyingZoom = false
                }
            }
        } else {
            zoomRatio = state.zoomRatio
            linearZoom = state.linearZoom
            if (want != null && abs(state.zoomRatio - want) > 0.05f) rememberZoom(state.zoomRatio)
        }
        publish()
    }

    /** ++ and --. Six presses from the minimum reach the maximum. */
    fun stepSixth(zoomIn: Boolean) {
        setLinearZoom(ZoomStep.sixth(currentLinear(), zoomIn))
    }

    /** + and -. One pixel of the active array. USB steps the integer control until the frame crop changes. */
    fun stepOnePixel(zoomIn: Boolean) {
        if (usbId.isNotEmpty() && active == null) {
            val frame = usbFramePixels() ?: return
            val (low, high) = usb.zoomRange()
            if (high <= low) return
            val ratio = usb.stepOneFramePixel(frame.first, frame.second, zoomIn)
            minZoom = low
            maxZoom = high
            zoomRatio = ratio.coerceIn(low, high)
            linearZoom = (zoomRatio - low) / (high - low)
            rememberZoom(zoomRatio)
            publish()
            return
        }
        val (low, high) = zoomEnds()
        val array = cropArray() ?: return
        setLinearZoom(
            ZoomStep.onePixel(
                currentLinear(),
                low,
                high,
                array.first,
                array.second,
                zoomIn,
                cropWidth = !usingCamera2,
            ),
        )
    }

    private fun usbFramePixels(): Pair<Int, Int>? {
        val frame = usbFrame ?: return null
        if (frame.width < 2 || frame.height < 2) return null
        return frame.width to frame.height
    }

    private fun currentLinear(): Float {
        if (usingCamera2) return linearZoom
        return camera?.cameraInfo?.zoomState?.value?.linearZoom ?: linearZoom
    }

    private fun zoomEnds(): Pair<Float, Float> {
        if (usingCamera2) return minZoom to maxZoom
        val state = camera?.cameraInfo?.zoomState?.value
        if (state != null) return state.minZoomRatio to state.maxZoomRatio
        return minZoom to maxZoom
    }

    private fun cropArray(): Pair<Int, Int>? {
        if (usingCamera2) return camera2?.activeArray()
        val info = active ?: return null
        val rect = characteristics(cameraId(info))?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?: return null
        if (rect.width() < 2 || rect.height() < 2) return null
        return rect.width() to rect.height()
    }

    fun focusAt(x: Float, y: Float, factory: MeteringPointFactory) {
        if (usbThermal) return
        val point = factory.createPoint(x, y)
        if (usingCamera2) {
            camera2?.focus(point.x, point.y)
            return
        }
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        try {
            camera?.cameraControl?.startFocusAndMetering(action)
        } catch (_: Exception) {
        }
    }

    /** A tap on the colourised picture. A tap on the scale bar does not move the crosshair. */
    fun moveThermalCrosshair(nx: Float, ny: Float) {
        if (!usbThermal) return
        val image = usbFrame ?: return
        val hit = crosshairFromTap(nx, ny, thermalWidth, image.width, thermalHeight) ?: return
        usb.setCrosshair(hit.first, hit.second)
    }

    fun snapshot(): SessionSnapshot {
        val info = active
        val direct = directId.isNotEmpty() && info == null && usbId.isEmpty()
        val onUsb = usbId.isNotEmpty() && info == null
        val front = if (direct) directFront else info != null && facingOf(info) == CameraSelector.LENS_FACING_FRONT
        val intrinsic = if (direct) directIntrinsic else info?.intrinsicZoomRatio ?: 1f
        val frame = displayedFrame()
        val infos = provider?.availableCameraInfos
        val openable = if (infos == null) emptySet() else openableCameraIds(infos)
        val recording = phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing
        return SessionSnapshot(
            phase = phase,
            zoomRatio = zoomRatio,
            minZoom = minZoom,
            maxZoom = maxZoom,
            linearZoom = linearZoom,
            lenses = infos?.let { choices(it) } ?: emptyList(),
            activeFront = front,
            activeIntrinsic = intrinsic,
            message = message,
            saveFailed = saveFailed,
            frameWidth = frame.first,
            frameHeight = frame.second,
            cameraBlocked = cameraBlocked,
            cameraFault = if (cameraBlocked) cameraFault else null,
            showingTake = takeLive,
            activeId = when {
                onUsb -> usbId
                direct -> directId
                else -> info?.let { cameraId(it) } ?: ""
            },
            openableIds = openable,
            described = if (infos == null) emptyList() else describedLenses(infos, openable),
            directPreview = direct && !takeLive && !openingTake && !recording,
            directEpoch = directEpoch,
            usbCameras = usbListed,
            usbPreview = onUsb && !takeLive && !openingTake && !recording,
            thermal = usbThermal && onUsb,
        )
    }

    private fun displayedFrame(): Pair<Int, Int> {
        val recorded = takeSize
        if (usbId.isNotEmpty() && active == null && !takeLive && !openingTake) {
            val frame = usbFrame
            if (frame != null && frame.width > 0 && frame.height > 0) return frame.width to frame.height
        }
        if (directId.isNotEmpty() && active == null && !takeLive && !openingTake) {
            val frame = directFrame
            if (frame != null && frame.width > 0 && frame.height > 0) return frame.width to frame.height
        }
        if ((takeLive || openingTake) && recorded != null) {
            val front = active != null && facingOf(active!!) == CameraSelector.LENS_FACING_FRONT
            val frame = recordingDisplayFrame(
                recorded,
                sensorKnown,
                sensorOrientation,
                displayDegrees(rotation),
                front,
                onScreenFrame,
            )
            if (sensorKnown) onScreenFrame = frame
            return frame.width to frame.height
        }
        val preview = previewDisplaySize()
        if (preview != null) onScreenFrame = preview
        return if (preview != null) preview.width to preview.height else 0 to 0
    }

    private fun previewDisplaySize(): FrameSize? {
        val info = previewUse?.resolutionInfo ?: return null
        val size = info.resolution
        if (size.width <= 0 || size.height <= 0) return null
        val swap = info.rotationDegrees % 180 != 0
        return if (swap) FrameSize(size.height, size.width) else FrameSize(size.width, size.height)
    }

    /** A missing angle stays unknown. Zero is a real angle only when the camera reports it. */
    private fun rememberSensor(id: String) {
        val angle = characteristics(id)?.get(CameraCharacteristics.SENSOR_ORIENTATION)
        if (angle == null) {
            sensorKnown = false
            return
        }
        sensorOrientation = angle
        sensorKnown = true
    }

    private fun saveFailureSentence() = S("The recording could not be saved.")

    private fun returnToPreview() {
        openingTake = false
        takeLive = false
        usingCamera2 = false
        partEnd = null
        recordAudio = false
        take?.pcmTap = airPlayTap()
        takeSize = null
        if (usbId.isNotEmpty()) {
            active = null
            camera = null
            previewUse = null
            usb.stopStream()
            disarmUsbStall()
            phase = if (usbFrame != null && !cameraBlocked) Phase.Preview else Phase.Idle
            directEpoch += 1
            refreshHdmiMicrophone()
            publish()
            updateNotification()
            val exit = exitListener
            exitListener = null
            exit?.invoke()
            return
        }
        if (directId.isNotEmpty()) {
            active = null
            camera = null
            previewUse = null
            directCameraSize = null
            directFrame = directPreviewSize(directId)
            phase = if (directFrame != null && !cameraBlocked) Phase.Preview else Phase.Idle
            refreshHdmiMicrophone()
            publish()
            updateNotification()
            val exit = exitListener
            exitListener = null
            exit?.invoke()
            return
        }
        val info = active
        val surface = pendingSurface
        if (info != null && surface != null && provider != null && !cameraBlocked) {
            phase = Phase.Preview
        } else {
            phase = Phase.Idle
        }
        refreshHdmiMicrophone()
        publish()
        updateNotification()
        if (phase == Phase.Preview && camera == null && info != null && surface != null && provider != null) {
            previewUse = buildPreview()
            previewUse?.setSurfaceProvider(surface)
            previewUse?.setTargetRotation(rotation)
            bind(info, withVideo = false)
        }
        val exit = exitListener
        exitListener = null
        exit?.invoke()
    }

    private fun openCameraX(info: CameraInfo, size: FrameSize) {
        val cameraProvider = provider ?: run {
            failOpen()
            return
        }
        usingCamera2 = false
        releaseCamera2()
        armStoredZoom(info)
        val strategy = ResolutionStrategy(Size(size.width, size.height), ResolutionStrategy.FALLBACK_RULE_NONE)
        val previewBuilder = Preview.Builder()
        val preview = previewBuilder
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(strategy).build())
            .setTargetRotation(Surface.ROTATION_0)
            .build()
        previewUse = preview
        var reported = false
        preview.setSurfaceProvider { request ->
            val arrived = request.resolution
            if (!sizesMatch(arrived.width, arrived.height, size.width, size.height)) {
                request.willNotProvideSurface()
                if (!reported) {
                    reported = true
                    mainExecutor().execute { onCameraXMiss(info, size) }
                }
                return@setSurfaceProvider
            }
            val input = fan?.openInput(size.width, size.height)
            if (input == null) {
                request.willNotProvideSurface()
                if (!reported) {
                    reported = true
                    mainExecutor().execute { failOpen() }
                }
                return@setSurfaceProvider
            }
            request.provideSurface(input, mainExecutor()) { }
            if (!reported) {
                reported = true
                mainExecutor().execute { onSizeAccepted(info, size) }
            }
        }
        switching = true
        try {
            cameraProvider.unbindAll()
            camera = bindPreviewUseCases(cameraProvider, info, preview)
            active = info
            camera?.let { applyStoredZoom(it) }
            watchCamera(info)
        } catch (e: Exception) {
            Log.e(TAG, "take bind ${e.message}")
            if (!reported) onCameraXMiss(info, size)
        } finally {
            switching = false
        }
    }

    private fun onCameraXMiss(info: CameraInfo, size: FrameSize) {
        if (!openingTake && !takeLive) return
        val id = cameraId(info)
        SettingsStore(this).rememberMiss(id, size.width, size.height)
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        previewUse = null
        if (camera2Session().supports(id, size)) openCamera2(info, size) else failOpen()
    }

    private fun openCamera2(info: CameraInfo, size: FrameSize) {
        val id = cameraId(info)
        val session = camera2Session()
        if (!session.supports(id, size)) {
            failOpen()
            return
        }
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        previewUse = null
        usingCamera2 = true
        armStoredZoom(info)
        val input = fan?.openInput(size.width, size.height) ?: run {
            failOpen()
            return
        }
        val fps = fpsFor(id)
        session.open(id, size, input, fps, storedZoomFor(info), object : Camera2Session.Callbacks {
            override fun onOpened(sensor: Int, front: Boolean, flash: Boolean, min: Float, max: Float) {
                mainExecutor().execute {
                    rememberSensor(id)
                    minZoom = min
                    maxZoom = max
                    val ratio = camera2?.zoomRatio() ?: storedZoomFor(info)
                    requestedZoom = storedZoomFor(info)
                    zoomRatio = ratio
                    linearZoom = camera2?.linearZoom() ?: linearFromRatio(ratio, min, max)
                    onSizeAccepted(info, size)
                }
            }

            override fun onFailed() {
                mainExecutor().execute {
                    if (usbId.isNotEmpty()) return@execute
                    failOpen()
                }
            }

            override fun onDisconnected() {
                mainExecutor().execute {
                    if (usbId.isNotEmpty()) return@execute
                    if (phase == Phase.Recording || phase == Phase.Paused) {
                        message = S("The camera was lost. The recording was saved.")
                        stopRecording()
                    }
                }
            }
        })
    }

    private fun onSizeAccepted(info: CameraInfo, size: FrameSize) {
        if (phase == Phase.Finalizing) return
        if (takeLive) {
            active = info
            take?.endReopen()
            publish()
            return
        }
        if (!openingTake && phase != Phase.Recording) return
        active = info
        takeSize = size
        io.execute {
            val started = startMux(info, size)
            mainExecutor().execute {
                if (phase == Phase.Finalizing || !openingTake) {
                    val orphan = take
                    take = null
                    orphan?.abort()
                    return@execute
                }
                if (!started) {
                    failOpen()
                    return@execute
                }
                takeLive = true
                openingTake = false
                phase = Phase.Recording
                beginMark(SystemClock.elapsedRealtime())
                take?.noteMark(markOffsetMs)
                handler.removeCallbacks(storageTick)
                handler.postDelayed(storageTick, 5_000)
                publish()
                updateNotification()
            }
        }
    }

    private fun startMux(info: CameraInfo, size: FrameSize): Boolean {
        val draw = fan ?: return false
        val store = SettingsStore(this)
        val id = cameraId(info)
        rememberSensor(id)
        startDisplayDegrees = displayDegrees(rotation)
        val front = facingOf(info) == CameraSelector.LENS_FACING_FRONT
        val turns = videoQuarterTurns(sensorOrientation, startDisplayDegrees, front)
        draw.setTurns(turns, 0)
        val spec = specFor(info, size)
        val recorder = TakeRecorder(
            this,
            onPaddingEncoder = { name -> SettingsStore(this).rememberPadding(name) },
            onPartUri = { uri -> SettingsStore(this).rememberOpenPart(uri) },
            onNextSpec = { current -> freshSpec(current) },
            endOfTake = { partEnd },
            onMicEvent = { event -> noteMic(event) },
        )
        store.takeInterrupted = true
        releaseHdmiPreviewCapture()
        releaseAirPlayPreviewCapture()
        val ok = recorder.start(draw, spec)
        if (!ok) {
            recorder.abort()
            return false
        }
        take = recorder
        takeFps = spec.fps
        refreshHdmiMicrophone()
        return true
    }

    /** A later part reads the preferences again. Size, lens, and the take clock stay. */
    private fun freshSpec(current: TakeSpec): TakeSpec {
        val store = SettingsStore(this)
        val fix = if (store.gpsInVideo) readFix(store) else null
        return current.copy(
            codec = store.videoCodec,
            bitrateMode = store.videoBitrateMode,
            customMbps = store.videoBitrateMbps,
            rateControl = store.rateControl,
            audioKbps = store.audioBitrateKbps,
            mic = current.mic,
            base = store.fileBase,
            splitGb = store.splitGigabytes,
            latitude = if (store.gpsInVideo) fix?.first ?: current.latitude else null,
            longitude = if (store.gpsInVideo) fix?.second ?: current.longitude else null,
            paddingEncoders = store.paddingEncoders(),
        )
    }

    fun recordingChoice(): Pair<FrameSize, Int>? {
        if (directId.isNotEmpty() && active == null) {
            val size = directRecordingSize(directId) ?: return null
            return size to fpsFor(directId)
        }
        val info = active ?: return null
        val size = recordingSize(info) ?: return null
        return size to fpsFor(cameraId(info))
    }

    private fun specFor(info: CameraInfo, size: FrameSize): TakeSpec {
        val store = SettingsStore(this)
        val id = cameraId(info)
        val front = facingOf(info) == CameraSelector.LENS_FACING_FRONT
        val backs = provider?.availableCameraInfos.orEmpty()
            .filter { facingOf(it) == CameraSelector.LENS_FACING_BACK }
            .map { it.intrinsicZoomRatio }
        val kind = lensKind(front, info.intrinsicZoomRatio, backs)
        val (focal, equiv) = focalLengths(id)
        val lens = lensNote(kind, focal, equiv)
        val degrees = videoQuarterTurns(sensorOrientation, startDisplayDegrees, front) * 90
        val zone = java.util.TimeZone.getDefault()
        val local = takeWallMs + zone.getOffset(takeWallMs)
        val startOfDayUs = (local % (24L * 60L * 60L * 1000L)) * 1000L
        return TakeSpec(
            size = size,
            fps = fpsFor(id),
            rotationDegrees = degrees,
            codec = store.videoCodec,
            bitrateMode = store.videoBitrateMode,
            customMbps = store.videoBitrateMbps,
            rateControl = store.rateControl,
            audioKbps = store.audioBitrateKbps,
            mic = recordAudio,
            base = store.fileBase,
            stamp = takeStamp,
            splitGb = store.splitGigabytes,
            latitude = takeFix?.first,
            longitude = takeFix?.second,
            lens = lens,
            wallMs = takeWallMs,
            startOfDayUs = startOfDayUs,
            paddingEncoders = store.paddingEncoders(),
        ).withAudio(false, null)
    }

    private fun reopen(info: CameraInfo, size: FrameSize) {
        active = info
        val id = cameraId(info)
        val store = SettingsStore(this)
        val missed = store.misses().contains(missKey(id, size.width, size.height))
        releaseTakeCamera()
        if (captureDriver(missed) == CaptureDriver.Camera2) openCamera2(info, size) else openCameraX(info, size)
    }

    private fun failOpen() {
        if (phase == Phase.Finalizing) return
        if (takeLive) {
            message = S("The camera was lost. The recording was saved.")
            stopRecording()
            return
        }
        openingTake = false
        takeLive = false
        message = S("The camera could not be opened.")
        releaseTakeCamera()
        val activeTake = take
        take = null
        if (activeTake != null) activeTake.abort()
        releaseFan()
        returnToPreview()
    }

    private fun releaseTakeCamera() {
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        previewUse = null
        releaseCamera2()
        usingCamera2 = false
    }

    private fun releaseCamera2() {
        try {
            camera2?.close()
        } catch (_: Exception) {
        }
        camera2 = null
    }

    private fun releaseFan() {
        try {
            fan?.detachPreview()
        } catch (_: Exception) {
        }
        try {
            fan?.release()
        } catch (_: Exception) {
        }
        fan = null
        if (remoteFramesWanted()) startAirPlayFrames(1280, 720)
    }

    private fun camera2Session(): Camera2Session {
        val existing = camera2
        if (existing != null) return existing
        val created = Camera2Session(this)
        camera2 = created
        return created
    }

    private fun watchCamera(info: CameraInfo) {
        val bound = camera ?: return
        val gen = ++generation
        bound.cameraInfo.zoomState.observe(this) { state ->
            if (gen != generation || state == null || usingCamera2) return@observe
            adoptZoom(state)
        }
        bound.cameraInfo.cameraState.observe(this) { state ->
            if (gen != generation || state == null) return@observe
            onCameraState(state)
        }
        active = info
    }

    private fun readFix(store: SettingsStore): Pair<Double, Double>? {
        if (!store.gpsInVideo) return null
        if (!(application as CameraCastApp).isForeground()) return null
        val lat = ForegroundFix.latitude
        val lon = ForegroundFix.longitude
        if (lat == null || lon == null) return null
        if (!freshFix(ForegroundFix.timeMs, System.currentTimeMillis())) return null
        return lat to lon
    }

    private fun noteInterruptedTake() {
        val store = SettingsStore(this)
        store.refreshMemory(appVersion(), Build.FINGERPRINT)
        if (!store.takeInterrupted) return
        for (raw in store.openPartUris()) {
            val uri = try {
                Uri.parse(raw)
            } catch (_: Exception) {
                null
            }
            if (uri != null && uri.scheme == "content") publishPendingUri(this, uri)
        }
        store.takeInterrupted = false
        message = S("The last recording was interrupted.")
    }

    private fun appVersion(): String {
        val name = try {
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
        val code = try {
            if (Build.VERSION.SDK_INT >= 28) {
                val info = if (Build.VERSION.SDK_INT >= 33) {
                    packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageInfo(packageName, 0)
                }
                info.longVersionCode.toString()
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionCode.toString()
            }
        } catch (_: Exception) {
            ""
        }
        return "$name:$code"
    }

    private fun cameraId(info: CameraInfo): String = try {
        Camera2CameraInfo.from(info).cameraId
    } catch (_: Exception) {
        ""
    }

    private fun characteristics(id: String): CameraCharacteristics? {
        if (id.isEmpty()) return null
        return try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            manager.getCameraCharacteristics(id)
        } catch (_: Exception) {
            null
        }
    }

    private fun fpsFor(id: String): Int {
        val ranges = characteristics(id)?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower to it.upper } ?: emptyList()
        return chooseFps(ranges)
    }

    private fun focalLengths(id: String): Pair<Float?, Float?> {
        val chars = characteristics(id) ?: return null to null
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val width = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
        val equiv = if (focal != null && width != null && width > 0f) focal * 36f / width else null
        return focal to equiv
    }

    private fun displayDegrees(rotation: Int): Int = when (rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun bind(info: CameraInfo, withVideo: Boolean) {
        val cameraProvider = provider ?: return
        val preview = previewUse ?: return
        switching = true
        val gen = ++generation
        armStoredZoom(info)
        try {
            cameraProvider.unbindAll()
            camera = bindPreviewUseCases(cameraProvider, info, preview)
            active = info
            rememberSensor(cameraId(info))
            val bound = camera ?: return
            applyStoredZoom(bound)
            bound.cameraInfo.zoomState.observe(this) { state ->
                if (gen != generation || state == null) return@observe
                adoptZoom(state)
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
        if (switching || usbId.isNotEmpty() || phase == Phase.Finalizing) return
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
        if (switching || phase == Phase.Finalizing || !screenOff || !cameraClosed) return
        if (phase != Phase.Recording && phase != Phase.Paused) return
        message = S("The screen turned off and the camera was lost. The recording was saved.")
        stopRecording()
    }

    private fun choose(infos: List<CameraInfo>): CameraInfo? {
        val store = SettingsStore(this)
        if (eachLensSelected(store.advancedCameras, store.rearLensesAsOne)) {
            val id = store.selectedCameraId
            val match = infos.firstOrNull { id.isNotEmpty() && cameraId(it) == id }
            if (match != null) return match
        }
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
        for (info in backs) list.add(choiceFor(info, rearLabel(info.intrinsicZoomRatio, values)))
        val advanced = SettingsStore(this).advancedCameras
        val order = orderedFronts(advanced, fronts.map { BuiltInLens(cameraId(it), true, it.intrinsicZoomRatio) })
        val used = HashSet<CameraInfo>()
        for (lens in order) {
            val info = fronts.firstOrNull {
                it !in used && cameraId(it) == lens.id && it.intrinsicZoomRatio == lens.intrinsic
            } ?: continue
            used.add(info)
            list.add(choiceFor(info, S("Front")))
        }
        return list
    }

    private fun choiceFor(info: CameraInfo, label: String): LensChoice {
        val id = cameraId(info)
        return LensChoice(
            facingOf(info) == CameraSelector.LENS_FACING_FRONT,
            info.intrinsicZoomRatio,
            label,
            id,
            focalLengths(id).first,
            physicalIdsOf(id),
        )
    }

    private fun openableCameraIds(infos: List<CameraInfo>): Set<String> {
        val reported = infos.map { cameraId(it) }.filter { it.isNotEmpty() }.toSet()
        val listed = try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            manager.cameraIdList.toSet()
        } catch (_: Exception) {
            emptySet()
        }
        return reported + listed
    }

    private fun describedLenses(infos: List<CameraInfo>, openable: Set<String>): List<LensChoice> {
        val known = infos.map { cameraId(it) }.filter { it.isNotEmpty() }.toSet()
        val out = ArrayList<LensChoice>()
        val seen = HashSet<String>()
        for (info in infos) {
            for (physical in physicalIdsOf(cameraId(info))) {
                if (physical in known || physical !in openable || physical in seen) continue
                val lens = describedChoice(physical) ?: continue
                out.add(lens)
                seen.add(physical)
            }
        }
        return out
    }

    private fun leaveDirect() {
        if (directId.isEmpty()) return
        val recording = takeLive || openingTake ||
            phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing
        directId = ""
        directFrame = null
        directCameraSize = null
        if (!recording) {
            directSurface = null
            releaseFan()
            releaseCamera2()
            usingCamera2 = false
            publish()
        }
    }

    private fun listedByManager(id: String): Boolean = try {
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        id in manager.cameraIdList
    } catch (_: Exception) {
        false
    }

    private fun restoreUnreported(infos: List<CameraInfo>): Boolean {
        if (!eachLens()) return false
        val id = SettingsStore(this).selectedCameraId
        if (id.isEmpty() || infos.any { cameraId(it) == id } || !listedByManager(id)) return false
        val choice = describedChoice(id) ?: return false
        enterDirect(choice, breakSpan = true)
        return true
    }

    private fun enterDirect(choice: LensChoice, breakSpan: Boolean) {
        val id = choice.id
        if (id.isEmpty()) return
        val same = directId == id && active == null
        val recording = phase == Phase.Recording || phase == Phase.Paused || takeLive || openingTake
        if (recording && !breakSpan && !same) return
        if (same) {
            publish()
            return
        }
        val size = if (recording) directRecordingSize(id) else directPreviewSize(id)
        if (size == null) {
            message = S("The camera could not be opened.")
            publish()
            return
        }
        SettingsStore(this).selectedCameraId = id
        directFront = choice.front
        directIntrinsic = choice.intrinsic
        directId = id
        active = null
        directEpoch += 1
        if (recording) {
            switchDirectRecording(size)
            return
        }
        directFrame = size
        directCameraSize = null
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        previewUse = null
        generation += 1
        releaseCamera2()
        releaseFan()
        usingCamera2 = false
        phase = Phase.Preview
        publish()
    }

    private fun switchDirectRecording(size: FrameSize) {
        partEnd = TakeEnd.Switch
        val previous = takeSize
        val spec = specForDirect(directId, size)
        val changed = audioFormatChanged(
            take?.audioRate() ?: Chirp.SAMPLE_RATE,
            take?.audioChannelCount() ?: 1,
            spec.pcmRate,
            spec.pcmChannels,
        )
        if (sameRecordingSize(previous, size) && !changed) {
            take?.markSettings(spec)
            take?.beginReopen()
            rememberSensor(directId)
            publish()
            reopenDirect(size)
            return
        }
        take?.beginReopen()
        take?.rollForSize(spec)
        takeSize = size
        rememberSensor(directId)
        publish()
        reopenDirect(size)
    }

    private fun reopenDirect(size: FrameSize) {
        releaseTakeCamera()
        openCamera2Direct(directId, size)
    }

    /** Preview for a camera CameraX does not report. The activity owns [surface]. */
    fun attachDirectPreview(surface: Surface?, width: Int, height: Int) {
        val recording = takeLive || openingTake ||
            phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing
        if (directId.isEmpty() || recording) {
            if (surface == null) directSurface = null
            return
        }
        if (surface == null) {
            directSurface = null
            directViewW = 0
            directViewH = 0
            directCameraSize = null
            releaseFan()
            releaseCamera2()
            usingCamera2 = false
            return
        }
        directSurface = surface
        directViewW = width
        directViewH = height
        if (width < 2 || height < 2) return
        val size = directFrame ?: directPreviewSize(directId) ?: return
        if (directCameraSize == size && usingCamera2 && fan != null) {
            fan?.attachPreview(PreviewSink(surface, width, height))
            val turns = videoQuarterTurns(sensorOrientation, displayDegrees(rotation), directFront)
            fan?.setTurns(turns, 0)
            return
        }
        openDirectPreview(surface, width, height, size)
    }

    private fun retargetDirectPreview() {
        directFrame = directPreviewSize(directId)
        directCameraSize = null
        directEpoch += 1
        val surface = directSurface
        if (surface == null || directViewW < 2 || directViewH < 2) {
            publish()
            return
        }
        val size = directFrame ?: return
        openDirectPreview(surface, directViewW, directViewH, size)
    }

    private fun openDirectPreview(surface: Surface, viewW: Int, viewH: Int, size: FrameSize) {
        generation += 1
        val gen = generation
        releaseFan()
        releaseCamera2()
        usingCamera2 = false
        val draw = FrameFan()
        if (!draw.start()) {
            directOpenFailed()
            return
        }
        fan = draw
        if (remoteFramesWanted()) startAirPlayFrames(size.width, size.height)
        val input = draw.openInput(size.width, size.height)
        if (input == null) {
            directOpenFailed()
            return
        }
        draw.attachPreview(PreviewSink(surface, viewW, viewH))
        val session = camera2Session()
        if (!session.supports(directId, size)) {
            directOpenFailed()
            return
        }
        usingCamera2 = true
        directCameraSize = size
        directFrame = size
        val zoom = SettingsStore(this).zoomForCamera(directId)
        requestedZoom = zoom
        zoomRatio = zoom
        val id = directId
        session.open(id, size, input, fpsFor(id), zoom, object : Camera2Session.Callbacks {
            override fun onOpened(sensor: Int, front: Boolean, flash: Boolean, min: Float, max: Float) {
                mainExecutor().execute {
                    if (gen != generation || directId != id) return@execute
                    rememberSensor(id)
                    minZoom = min
                    maxZoom = max
                    val ratio = camera2?.zoomRatio() ?: zoom
                    requestedZoom = zoom
                    zoomRatio = ratio
                    linearZoom = camera2?.linearZoom() ?: linearFromRatio(ratio, min, max)
                    val turns = videoQuarterTurns(sensorOrientation, displayDegrees(rotation), directFront)
                    fan?.setTurns(turns, 0)
                    if (phase != Phase.Recording && phase != Phase.Paused && phase != Phase.Finalizing) {
                        phase = Phase.Preview
                    }
                    publish()
                }
            }

            override fun onFailed() {
                mainExecutor().execute {
                    if (gen != generation) return@execute
                    directOpenFailed()
                }
            }

            override fun onDisconnected() {
                mainExecutor().execute {
                    if (gen != generation) return@execute
                    if (phase == Phase.Recording || phase == Phase.Paused) {
                        message = S("The camera was lost. The recording was saved.")
                        stopRecording()
                    } else {
                        directOpenFailed()
                    }
                }
            }
        })
    }

    private fun directOpenFailed() {
        if (takeLive || openingTake || phase == Phase.Recording || phase == Phase.Paused) {
            failOpen()
            return
        }
        directCameraSize = null
        message = S("The camera could not be opened.")
        releaseFan()
        releaseCamera2()
        usingCamera2 = false
        publish()
    }

    private fun openCamera2Direct(id: String, size: FrameSize) {
        val session = camera2Session()
        if (!session.supports(id, size)) {
            failOpen()
            return
        }
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        camera = null
        previewUse = null
        usingCamera2 = true
        val zoom = SettingsStore(this).zoomForCamera(id)
        requestedZoom = zoom
        zoomRatio = zoom
        val input = fan?.openInput(size.width, size.height) ?: run {
            failOpen()
            return
        }
        session.open(id, size, input, fpsFor(id), zoom, object : Camera2Session.Callbacks {
            override fun onOpened(sensor: Int, front: Boolean, flash: Boolean, min: Float, max: Float) {
                mainExecutor().execute {
                    rememberSensor(id)
                    minZoom = min
                    maxZoom = max
                    val ratio = camera2?.zoomRatio() ?: zoom
                    requestedZoom = zoom
                    zoomRatio = ratio
                    linearZoom = camera2?.linearZoom() ?: linearFromRatio(ratio, min, max)
                    onSizeAcceptedDirect(size)
                }
            }

            override fun onFailed() {
                mainExecutor().execute {
                    if (usbId.isNotEmpty()) return@execute
                    failOpen()
                }
            }

            override fun onDisconnected() {
                mainExecutor().execute {
                    if (usbId.isNotEmpty()) return@execute
                    if (phase == Phase.Recording || phase == Phase.Paused) {
                        message = S("The camera was lost. The recording was saved.")
                        stopRecording()
                    }
                }
            }
        })
    }

    private fun onSizeAcceptedDirect(size: FrameSize) {
        if (phase == Phase.Finalizing) return
        if (takeLive) {
            take?.endReopen()
            publish()
            return
        }
        if (!openingTake && phase != Phase.Recording) return
        takeSize = size
        io.execute {
            val started = startMuxDirect(size)
            mainExecutor().execute {
                if (phase == Phase.Finalizing || !openingTake) {
                    val orphan = take
                    take = null
                    orphan?.abort()
                    return@execute
                }
                if (!started) {
                    failOpen()
                    return@execute
                }
                takeLive = true
                openingTake = false
                phase = Phase.Recording
                beginMark(SystemClock.elapsedRealtime())
                take?.noteMark(markOffsetMs)
                handler.removeCallbacks(storageTick)
                handler.postDelayed(storageTick, 5_000)
                publish()
                updateNotification()
            }
        }
    }

    private fun startMuxDirect(size: FrameSize): Boolean {
        val draw = fan ?: return false
        val store = SettingsStore(this)
        rememberSensor(directId)
        startDisplayDegrees = displayDegrees(rotation)
        val turns = videoQuarterTurns(sensorOrientation, startDisplayDegrees, directFront)
        draw.setTurns(turns, 0)
        val spec = specForDirect(directId, size)
        val recorder = TakeRecorder(
            this,
            onPaddingEncoder = { name -> SettingsStore(this).rememberPadding(name) },
            onPartUri = { uri -> SettingsStore(this).rememberOpenPart(uri) },
            onNextSpec = { current -> freshSpec(current) },
            endOfTake = { partEnd },
            onMicEvent = { event -> noteMic(event) },
        )
        store.takeInterrupted = true
        releaseHdmiPreviewCapture()
        releaseAirPlayPreviewCapture()
        val ok = recorder.start(draw, spec)
        if (!ok) {
            recorder.abort()
            return false
        }
        take = recorder
        takeFps = spec.fps
        refreshHdmiMicrophone()
        return true
    }

    private fun specForDirect(id: String, size: FrameSize): TakeSpec {
        val store = SettingsStore(this)
        val front = directFront
        val backs = provider?.availableCameraInfos.orEmpty()
            .filter { facingOf(it) == CameraSelector.LENS_FACING_BACK }
            .map { it.intrinsicZoomRatio }
            .toMutableList()
        if (!front) backs.add(directIntrinsic)
        val kind = lensKind(front, directIntrinsic, backs)
        val (focal, equiv) = focalLengths(id)
        val lens = lensNote(kind, focal, equiv)
        val degrees = videoQuarterTurns(sensorOrientation, startDisplayDegrees, front) * 90
        val zone = java.util.TimeZone.getDefault()
        val local = takeWallMs + zone.getOffset(takeWallMs)
        val startOfDayUs = (local % (24L * 60L * 60L * 1000L)) * 1000L
        return TakeSpec(
            size = size,
            fps = fpsFor(id),
            rotationDegrees = degrees,
            codec = store.videoCodec,
            bitrateMode = store.videoBitrateMode,
            customMbps = store.videoBitrateMbps,
            rateControl = store.rateControl,
            audioKbps = store.audioBitrateKbps,
            mic = recordAudio,
            base = store.fileBase,
            stamp = takeStamp,
            splitGb = store.splitGigabytes,
            latitude = takeFix?.first,
            longitude = takeFix?.second,
            lens = lens,
            wallMs = takeWallMs,
            startOfDayUs = startOfDayUs,
            paddingEncoders = store.paddingEncoders(),
        ).withAudio(false, null)
    }

    private fun defaultFocal(front: Boolean): Float? {
        val same = provider?.availableCameraInfos.orEmpty().filter {
            (facingOf(it) == CameraSelector.LENS_FACING_FRONT) == front
        }
        val best = same.minByOrNull { abs(it.intrinsicZoomRatio - 1f) } ?: return null
        return focalLengths(cameraId(best)).first
    }

    private fun directRecordingSize(id: String): FrameSize? {
        val sizes = streamSizes(id) ?: return null
        return selectRecordingSize(sizes, SettingsStore(this).qualityCap)
    }

    private fun directPreviewSize(id: String): FrameSize? {
        val sizes = streamSizes(id) ?: return null
        val recording = directRecordingSize(id) ?: return sizes.maxByOrNull { it.pixels }
        return previewSizeForRecording(sizes, recording, previewLimit)
    }

    private fun streamSizes(id: String): List<FrameSize>? {
        val chars = characteristics(id) ?: return null
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val texture = map.getOutputSizes(android.graphics.SurfaceTexture::class.java)
            ?.map { FrameSize(it.width, it.height) }
            ?.filter { it.width > 0 && it.height > 0 }
            .orEmpty()
        if (texture.isEmpty()) return null
        val video = map.getOutputSizes(android.media.MediaRecorder::class.java)
            ?.map { FrameSize(it.width, it.height) }
            ?.filter { frame -> texture.any { it.width == frame.width && it.height == frame.height } }
            .orEmpty()
        return if (video.isNotEmpty()) video else texture
    }

    private fun describedChoice(id: String): LensChoice? {
        val chars = characteristics(id) ?: return null
        val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: return null
        val front = facing == CameraCharacteristics.LENS_FACING_FRONT
        if (!front && facing != CameraCharacteristics.LENS_FACING_BACK) return null
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val ratio = if (focal == null) null else intrinsicFromFocal(focal, defaultFocal(front) ?: 0f)
        val intrinsic = ratio ?: 1f
        return LensChoice(front, intrinsic, "", id, focal, emptyList())
    }

    private fun physicalIdsOf(id: String): List<String> {
        if (Build.VERSION.SDK_INT < 28 || id.isEmpty()) return emptyList()
        val chars = characteristics(id) ?: return emptyList()
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return emptyList()
        if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) {
            return emptyList()
        }
        return try {
            chars.physicalCameraIds.toList()
        } catch (_: Exception) {
            emptyList()
        }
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

    /** Builds a new Preview for [active] at the recording frame, lowered by the display cap. */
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

    /** While a take is open, the preview shows that take's size. */
    private fun previewRecordingFrame(info: CameraInfo): FrameSize? {
        if (takeLive || openingTake) return takeSize ?: recordingSize(info)
        return recordingSize(info)
    }

    private fun lowStorage(): Boolean {
        val size = takeSize
        val rate = if (size == null) {
            8_000_000
        } else {
            val known = take?.videoBitrate() ?: 0
            if (known > 0) known else autoVideoBitrate(size.width, size.height, takeFps)
        }
        return freeBytes() < storageFloorBytes(rate)
    }

    private fun freeBytes(): Long {
        val dir = moviesDir()
        if (!dir.exists()) dir.mkdirs()
        return try {
            StatFs(dir.absolutePath).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun microphoneChoices(): List<MicInput> = micChoices(inputMics(this), usbId.isNotEmpty(), usbMicLabel())

    private fun usbMicLabel(): String {
        val name = usbListed.firstOrNull { it.id == usbId }?.productName?.trim().orEmpty()
        return if (name.isEmpty()) S("USB camera") else name
    }

    private fun snapshotMics(store: SettingsStore, phone: Boolean) {
        snapRecord = store.recordAudio
        snapPhone = phone
        snapExplicit = store.movieMic
        snapMulti = store.multiMic
        snapExtras = store.extraMicIds().toList()
    }

    private fun audioRoute(usbAudioOpen: Boolean): AudioRoute = routeAudio(
        recordSetting = snapRecord,
        phoneMicAllowed = snapPhone,
        explicit = snapExplicit,
        multiMic = snapMulti,
        extraIds = snapExtras,
        usbAudioOpen = usbAudioOpen,
        inputs = inputMics(this),
        usbLabel = usbMicLabel(),
    )

    private fun TakeSpec.withAudio(usbAudioOpen: Boolean, layout: UsbAudioLayout?): TakeSpec {
        val route = audioRoute(usbAudioOpen)
        val rate = if (route.usbAudio) layout?.sampleRate ?: Chirp.SAMPLE_RATE else Chirp.SAMPLE_RATE
        val channels = if (route.usbAudio) layout?.channels ?: 1 else 1
        return copy(
            mic = route.mic,
            usbAudio = route.usbAudio,
            pcmRate = rate,
            pcmChannels = channels,
            chirpInTrack = route.chirpInTrack,
            movieDeviceId = route.deviceId,
            extraMics = route.extras,
        )
    }

    private fun noteMic(event: MicEvent) {
        mainExecutor().execute {
            when (event) {
                MicEvent.Fallback -> movieMicFellBack = true
                is MicEvent.Skipped -> if (event.label !in skippedMicNames) skippedMicNames.add(event.label)
                is MicEvent.Ended -> {
                    message = S("%1\$s stopped.", event.label)
                    publish()
                    return@execute
                }
            }
            showMicStatus()
            publish()
        }
    }

    private fun showMicStatus() {
        val names = skippedMicNames.joinToString(", ")
        message = when {
            movieMicFellBack && names.isNotEmpty() ->
                S("The phone microphone is being used. %1\$s was not recorded.", names)
            movieMicFellBack ->
                S("The chosen microphone could not be opened. The phone microphone is being used.")
            names.isNotEmpty() -> S("%1\$s was not recorded.", names)
            else -> message
        }
    }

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
        if ((recordAudio && hasMic()) || hdmiMicLive || (airPlayLive && SettingsStore(this).recordAudio && hasMic()) ||
            (dlnaLive && SettingsStore(this).recordAudio && hasMic())
        ) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        return type
    }

    private fun selector(info: CameraInfo): CameraSelector {
        val id = cameraId(info)
        if (eachLens() && id.isNotEmpty()) {
            return CameraSelector.Builder().addCameraFilter { cameras ->
                val hit = cameras.filter { cameraId(it) == id }
                if (hit.isEmpty()) cameras else listOf(hit.first())
            }.build()
        }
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
        if (usingCamera2) return camera2?.torch(on) == true
        val cam = camera ?: return false
        return try {
            if (!cam.cameraInfo.hasFlashUnit()) return false
            cam.cameraControl.enableTorch(on)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun applyCameraSettings() {
        if (!SettingsStore(this).advancedCameras && usbId.isNotEmpty()) leaveUsbToBack(removed = false)
        else publish()
    }

    fun attachUsbPreview(surface: Surface?, width: Int, height: Int) {
        val recording = takeLive || openingTake ||
            phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing
        if (usbId.isEmpty() || recording) return
        if (surface == null) {
            usb.stopStream()
            disarmUsbStall()
            releaseFan()
            return
        }
        val mode = usbMode ?: return
        val size = usbFrame ?: return
        if (width < 2 || height < 2) return
        val draw = fan
        if (draw != null) {
            draw.attachPreview(PreviewSink(surface, width, height))
            draw.setTurns(0, 0)
            if (!usb.sawFrame) startUsbPreview(draw, surface, width, height, mode, size)
            return
        }
        startUsbPreview(null, surface, width, height, mode, size)
    }

    private val usbPoll = object : Runnable {
        override fun run() {
            refreshUsbDevices()
            handler.postDelayed(this, 1000)
        }
    }

    private val usbStall = object : Runnable {
        override fun run() {
            if (usbId.isEmpty() || phase == Phase.Finalizing || usbStreamStartedMs == 0L) return
            val now = SystemClock.elapsedRealtime()
            val decision = usbStallDecision(
                nowMs = now,
                streamStartedMs = usbStreamStartedMs,
                warmupMs = usbWarmupMs,
                rawFrameMs = usb.rawFrameMs,
                decodedFrameMs = usb.decodedFrameMs,
            )
            if (decision == UsbStallDecision.None) {
                if (usb.decodedFrameMs != 0L && usbRecoveries != 0) {
                    take?.endReopen()
                    usbRecoveries = 0
                }
                handler.postDelayed(this, 500)
                return
            }
            val connected = try {
                listedUsbCameras(this@SessionService).any { it.id == usbId }
            } catch (_: Exception) {
                true
            }
            Log.i(USB_LOG, "timeout $usbId $decision")
            when (usbRecoveryStep(decision, connected, usbRecoveries)) {
                UsbRecovery.Stay -> handler.postDelayed(this, 500)
                UsbRecovery.Reopen -> {
                    usbRecoveries += 1
                    Log.i(USB_LOG, "reopen $usbRecoveries $decision")
                    reopenSameUsb()
                }
                UsbRecovery.Leave -> {
                    val kind = usbLeaveKind(connected)
                    Log.i(USB_LOG, "fallback $kind")
                    leaveUsbToBack(removed = kind == UsbLeaveKind.Removed, pictureStopped = kind == UsbLeaveKind.PictureStopped)
                }
            }
        }
    }

    private fun refreshUsbDevices() {
        if (!SettingsStore(this).advancedCameras && usbId.isNotEmpty()) {
            leaveUsbToBack(removed = false)
            return
        }
        val listed = try {
            listedUsbCameras(this)
        } catch (_: Exception) {
            emptyList()
        }
        val gone = usbId.isNotEmpty() && listed.none { it.id == usbId }
        val changed = listed != usbListed
        usbListed = listed
        if (gone) {
            Log.i(USB_LOG, "fallback device gone")
            leaveUsbToBack(removed = true)
            return
        }
        if (changed) publish()
    }

    private fun enterUsb(id: String, breakSpan: Boolean) {
        if (!SettingsStore(this).advancedCameras) return
        if (!usbPermissionGranted(this, id)) return
        val same = usbId == id && active == null && usbMode != null
        val recording = phase == Phase.Recording || phase == Phase.Paused || takeLive || openingTake
        if (recording && !breakSpan && !same) return
        if (same) {
            publish()
            return
        }
        if (!usb.open(id)) {
            message = S("The camera could not be opened.")
            publish()
            return
        }
        val listed = usb.modes()
        val mode = usbOpenMode(listed, SettingsStore(this).qualityCap)
        if (mode == null) {
            usb.close()
            message = S("The camera could not be opened.")
            publish()
            return
        }
        val thermal = isThermalModes(listed)
        usbId = id
        usbMode = mode
        usbThermal = thermal
        usbRecoveries = 0
        usbWarmupMs = if (thermal) usb.holdbackMs() else 0L
        if (thermal) {
            thermalWidth = mode.width
            thermalHeight = mode.height / 2
            usbFrame = thermalOutputSize(mode.width, mode.height)
        } else {
            thermalWidth = 0
            thermalHeight = 0
            usbFrame = FrameSize(mode.width, mode.height)
        }
        generation += 1
        switching = true
        try {
            leaveDirect()
            try {
                provider?.unbindAll()
            } catch (_: Exception) {
            }
            camera = null
            previewUse = null
            releaseCamera2()
            usingCamera2 = false
            active = null
        } finally {
            switching = false
        }
        val range = usb.zoomRange()
        minZoom = range.first
        maxZoom = range.second
        val stored = SettingsStore(this).zoomForCamera(id).coerceIn(minZoom, maxZoom)
        zoomRatio = stored
        linearZoom = if (maxZoom <= minZoom) 0f else (zoomRatio - minZoom) / (maxZoom - minZoom)
        usb.setZoomRatio(zoomRatio)
        sensorOrientation = displayDegrees(rotation)
        sensorKnown = true
        directEpoch += 1
        val layout = usb.audioLayout()
        if (layout == null && SettingsStore(this).recordAudio && hasMic()) {
            message = S("The phone microphone is being used.")
        } else if (layout == null) {
            message = S("The USB camera has no audio.")
        }
        if (recording) {
            switchUsbRecording(usbFrame ?: FrameSize(mode.width, mode.height))
            return
        }
        generation += 1
        releaseFan()
        phase = Phase.Preview
        publish()
    }

    private fun switchUsbRecording(size: FrameSize) {
        partEnd = TakeEnd.Switch
        val spec = specForUsb(size)
        val changed = audioFormatChanged(
            take?.audioRate() ?: Chirp.SAMPLE_RATE,
            take?.audioChannelCount() ?: 1,
            spec.pcmRate,
            spec.pcmChannels,
        )
        if (sameRecordingSize(takeSize, size) && !changed) {
            take?.markSettings(spec)
            take?.beginReopen()
            publish()
            reopenUsb(size)
            return
        }
        take?.beginReopen()
        take?.rollForSize(spec)
        takeSize = size
        publish()
        reopenUsb(size)
    }

    private fun reopenUsb(size: FrameSize) {
        releaseTakeCamera()
        openUsbRecording(size)
    }

    private fun openUsbRecording(size: FrameSize) {
        val draw = fan
        val mode = usbMode
        if (draw == null || mode == null) {
            if (takeLive || openingTake) leaveUsbToBack(removed = false) else failOpen()
            return
        }
        sensorOrientation = displayDegrees(rotation)
        sensorKnown = true
        startDisplayDegrees = displayDegrees(rotation)
        usb.onPcm = { frame ->
            take?.offerExternalPcm(frame)
            val layout = usb.audioLayout()
            if (layout != null) take?.offerExtraUsb(frame, layout.channels, layout.sampleRate)
        }
        usb.onTemperature = { samples -> take?.offerTemperature(samples) }
        if (!usb.start(mode, draw, usbThermal)) {
            Log.e(USB_LOG, "stream start failed")
            if (takeLive || openingTake) take?.beginReopen()
            armUsbStall()
            return
        }
        armUsbStall()
        if (takeLive || openingTake && take != null) {
            take?.endReopen()
            publish()
            return
        }
        startUsbMux(size)
    }

    private fun startUsbMux(size: FrameSize) {
        if (usbMuxStarting || take != null || !openingTake) return
        usbMuxStarting = true
        io.execute {
            val started = startMuxUsb(size)
            mainExecutor().execute {
                usbMuxStarting = false
                if (phase == Phase.Finalizing || !openingTake) {
                    val orphan = take
                    take = null
                    orphan?.abort()
                    return@execute
                }
                if (!started) {
                    failOpen()
                    return@execute
                }
                takeLive = true
                openingTake = false
                phase = Phase.Recording
                beginMark(SystemClock.elapsedRealtime())
                take?.noteMark(markOffsetMs)
                handler.removeCallbacks(storageTick)
                handler.postDelayed(storageTick, 5_000)
                publish()
                updateNotification()
            }
        }
    }

    private fun startMuxUsb(size: FrameSize): Boolean {
        val draw = fan ?: return false
        val store = SettingsStore(this)
        sensorKnown = true
        sensorOrientation = displayDegrees(rotation)
        startDisplayDegrees = sensorOrientation
        draw.setTurns(0, 0)
        val spec = specForUsb(size)
        val recorder = TakeRecorder(
            this,
            onPaddingEncoder = { name -> SettingsStore(this).rememberPadding(name) },
            onPartUri = { uri -> SettingsStore(this).rememberOpenPart(uri) },
            onNextSpec = { current -> freshSpec(current) },
            endOfTake = { partEnd },
            onMicEvent = { event -> noteMic(event) },
        )
        store.takeInterrupted = true
        releaseHdmiPreviewCapture()
        releaseAirPlayPreviewCapture()
        val ok = recorder.start(draw, spec)
        if (!ok) {
            recorder.abort()
            return false
        }
        take = recorder
        takeFps = spec.fps
        takeSize = size
        refreshHdmiMicrophone()
        return true
    }

    private fun specForUsb(size: FrameSize): TakeSpec {
        val store = SettingsStore(this)
        val layout = usb.audioLayout()
        val name = usbListed.firstOrNull { it.id == usbId }?.productName?.trim().orEmpty()
        val lens = if (name.isEmpty()) "USB camera" else name
        val zone = java.util.TimeZone.getDefault()
        val local = takeWallMs + zone.getOffset(takeWallMs)
        val startOfDayUs = (local % (24L * 60L * 60L * 1000L)) * 1000L
        return TakeSpec(
            size = size,
            fps = usbMode?.fps ?: 30,
            rotationDegrees = 0,
            codec = store.videoCodec,
            bitrateMode = store.videoBitrateMode,
            customMbps = store.videoBitrateMbps,
            rateControl = store.rateControl,
            audioKbps = store.audioBitrateKbps,
            mic = recordAudio && layout == null,
            base = store.fileBase,
            stamp = takeStamp,
            splitGb = store.splitGigabytes,
            latitude = takeFix?.first,
            longitude = takeFix?.second,
            lens = lens,
            wallMs = takeWallMs,
            startOfDayUs = startOfDayUs,
            paddingEncoders = store.paddingEncoders(),
            pcmRate = layout?.sampleRate ?: Chirp.SAMPLE_RATE,
            pcmChannels = layout?.channels ?: 1,
            usbAudio = layout != null,
            saveTemperatures = usbThermal && store.rawTemperatures,
            temperatureWidth = thermalWidth,
            temperatureHeight = thermalHeight,
        ).withAudio(layout != null, layout)
    }

    private fun startUsbPreview(
        existing: FrameFan?,
        surface: Surface,
        width: Int,
        height: Int,
        mode: UsbMode,
        size: FrameSize,
    ) {
        generation += 1
        val draw = existing ?: FrameFan().also {
            if (!it.start()) return
            fan = it
        }
        if (existing == null) fan = draw
        if (remoteFramesWanted()) startAirPlayFrames(size.width, size.height)
        draw.attachPreview(PreviewSink(surface, width, height))
        draw.setTurns(0, 0)
        usb.onPcm = null
        usb.onTemperature = null
        if (!usb.start(mode, draw, usbThermal)) {
            Log.e(USB_LOG, "stream start failed")
            armUsbStall()
            return
        }
        armUsbStall()
        refreshHdmiMicrophone()
        phase = Phase.Preview
        usbFrame = size
        publish()
    }

    private fun armUsbStall() {
        usbStreamStartedMs = SystemClock.elapsedRealtime()
        handler.removeCallbacks(usbStall)
        handler.postDelayed(usbStall, 500)
    }

    private fun disarmUsbStall() {
        usbStreamStartedMs = 0L
        handler.removeCallbacks(usbStall)
    }

    private fun closeUsb(keepFan: Boolean) {
        usb.onPcm = null
        usb.onTemperature = null
        usb.stopStream()
        usb.close()
        usbId = ""
        usbMode = null
        usbFrame = null
        usbThermal = false
        thermalWidth = 0
        thermalHeight = 0
        usbRecoveries = 0
        usbWarmupMs = 0L
        usbMuxStarting = false
        disarmUsbStall()
        if (!keepFan && !takeLive && !openingTake) releaseFan()
    }

    private fun reopenSameUsb() {
        val id = usbId
        val mode = usbMode
        val size = usbFrame
        if (id.isEmpty() || mode == null) {
            armUsbStall()
            return
        }
        val draw = fan
        if (draw == null) {
            Log.e(USB_LOG, "reopen no fan")
            usb.close()
            armUsbStall()
            return
        }
        val recording = takeLive || openingTake ||
            phase == Phase.Recording || phase == Phase.Paused
        if (recording) take?.beginReopen()
        usb.close()
        val opened = try {
            usb.open(id)
        } catch (_: Exception) {
            false
        }
        if (!opened) {
            Log.e(USB_LOG, "reopen open failed")
            armUsbStall()
            return
        }
        val modes = usb.modes()
        val still = modes.firstOrNull { it == mode } ?: usbOpenMode(modes, SettingsStore(this).qualityCap)
        if (still == null) {
            Log.e(USB_LOG, "reopen modes failed")
            armUsbStall()
            return
        }
        val thermal = isThermalModes(modes)
        val nextSize = if (thermal) thermalOutputSize(still.width, still.height) else FrameSize(still.width, still.height)
        usbMode = still
        usbThermal = thermal
        usbWarmupMs = if (thermal) usb.holdbackMs() else 0L
        usbFrame = nextSize
        if (thermal) {
            thermalWidth = still.width
            thermalHeight = still.height / 2
        } else {
            thermalWidth = 0
            thermalHeight = 0
        }
        if (recording && size != null && !sameRecordingSize(size, nextSize)) {
            partEnd = TakeEnd.Switch
            take?.rollForSize(specForUsb(nextSize))
            takeSize = nextSize
        }
        usb.setZoomRatio(zoomRatio)
        usb.onPcm = if (recording) {
            { frame ->
                take?.offerExternalPcm(frame)
                val layout = usb.audioLayout()
                if (layout != null) take?.offerExtraUsb(frame, layout.channels, layout.sampleRate)
            }
        } else {
            null
        }
        usb.onTemperature = if (recording) {
            { samples -> take?.offerTemperature(samples) }
        } else {
            null
        }
        if (!usb.start(still, draw, thermal)) {
            Log.e(USB_LOG, "reopen stream failed")
            armUsbStall()
            if (!recording) refreshHdmiMicrophone()
            return
        }
        armUsbStall()
        if (!recording) refreshHdmiMicrophone()
        if (openingTake && take == null) startUsbMux(nextSize)
    }

    private fun leaveUsbToBack(removed: Boolean, pictureStopped: Boolean = false) {
        if (usbId.isEmpty()) return
        take?.endExtraUsb()
        val recording = takeLive || openingTake ||
            phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing
        closeUsb(keepFan = recording)
        if (removed) message = S("The camera was removed.")
        else if (pictureStopped) message = S("The USB camera is still connected and the picture stopped.")
        val back = defaultBack()
        if (back == null) {
            if (!recording) phase = Phase.Idle
            publish()
            if (hdmiRefreshOnUsbLeave()) refreshHdmiMicrophone()
            return
        }
        if (!recording) {
            active = back
            phase = Phase.Preview
            publish()
            val surface = pendingSurface
            if (surface != null && provider != null) {
                val preview = buildPreview().also { previewUse = it }
                preview.setSurfaceProvider(surface)
                preview.setTargetRotation(rotation)
                bind(back, withVideo = false)
            }
            if (hdmiRefreshOnUsbLeave()) refreshHdmiMicrophone()
            return
        }
        active = null
        val continueTake = phase != Phase.Finalizing && (openingTake || takeLive ||
            phase == Phase.Recording || phase == Phase.Paused)
        applySelection(back, continueTake = continueTake)
        if (hdmiRefreshOnUsbLeave()) refreshHdmiMicrophone()
    }

    private fun defaultBack(): CameraInfo? {
        val infos = provider?.availableCameraInfos ?: return null
        val backs = infos.filter { facingOf(it) == CameraSelector.LENS_FACING_BACK }
        return backs.minByOrNull { abs(it.intrinsicZoomRatio - 1f) } ?: infos.firstOrNull()
    }

    companion object {
        private const val TAG = "CameraCast"
        private const val USB_LOG = "CameraCastUsb"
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

/** A camera that has just opened reports 1. That is not a change of the saved ratio. */
internal fun adoptReportedZoom(requested: Float, reported: Float): Boolean {
    if (!requested.isFinite() || !reported.isFinite()) return false
    if (abs(reported - requested) <= 0.05f) return true
    if (abs(reported - 1f) <= 0.02f && abs(requested - 1f) > 0.05f) return false
    return true
}
