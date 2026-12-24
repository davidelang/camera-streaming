package com.davidlang.cameracast

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbManager
import android.hardware.display.DisplayManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle as AndroidBundle
import android.media.MediaRouter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import kotlin.math.abs
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.henry.kite.airplay.discovery.BleBeaconScanner
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
class MainActivity : AppCompatActivity() {
    private val store by lazy { SettingsStore(this) }
    private val gestures = GestureClassifier()
    private val volumeKeys = VolumeKeyClassifier()
    private val handler = Handler(Looper.getMainLooper())
    private var service: SessionService? = null
    private var latest: SessionSnapshot? = null
    private var pinchOrigin = 1f
    private var pinchLive = false
    private var pinchIn: Boolean? = null
    private var lensSignature = ""
    private var bandHasRoom = false
    private var lastToast: String? = null
    private var presentation: CameraPresentation? = null
    private var selectedReceiver = phoneReceiver()
    private var airPlayFinder: AirPlayFinder? = null
    private var dlnaFinder: DlnaFinder? = null
    private var airPlayPumping = false
    private var lastAirPlayNs = 0L
    private var pendingAirPlayId: String? = null
    private var pendingDlnaId: String? = null
    private var failedDisplayId: Int? = null
    private var framesCopied = 0
    private var pumping = false
    private var resumed = false
    private var facts = OutputFacts(false, false, false, false)
    private var presentationMode: FrameSize? = null
    private var leaving = false
    private var exitPending = false
    private var finishRemovesTask = false
    private var castStopArmed = false
    private var castDialogCancelable = false
    private var castDialog: AlertDialog? = null
    private var cameraDialog: AlertDialog? = null
    private var castLeave: LeaveKind? = null
    private val castStopTimeout = Runnable { settleCastStop() }
    private var serviceBound = false
    private var tipShowing = false
    private var laidFrameW = -1
    private var laidFrameH = -1
    private var dotPlaced = false
    private var awaitingCamera = false
    private var cameraPermissionInFlight = false
    private var airPlayScanAsked = false
    private var storageWarned = false
    private var sessionAllowed = false
    private var takeSurface: Surface? = null
    private var takeSinkW = 0
    private var takeSinkH = 0
    private var directSurface: Surface? = null
    private var directW = 0
    private var directH = 0
    private var directEpoch = -1
    private var directListenerSet = false
    private val fixListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            ForegroundFix.update(location)
        }

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: AndroidBundle?) = Unit
    }

    private val appVisibility: (Boolean) -> Unit = { foreground ->
        if (!isDestroyed) {
            if (!foreground) app().session()?.noteOutput(outputKeepsCamera(facts))
            else if (sessionAllowed) ensureSession()
            applyOrangeDot()
        }
    }

    private val manualLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        requestNeededPermissions()
    }
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        cameraPermissionInFlight = false
        if (awaitingCamera) {
            awaitingCamera = false
            SettingsStore(this).cameraAsked = true
            if (!hasCamera()) {
                showCameraGate()
                return@registerForActivityResult
            }
        }
        onPermissions()
        if (airPlaySenderAvailable(Build.VERSION.SDK_INT) && BleBeaconScanner.hasPermission(this)) {
            airPlayFinder?.refresh()
        }
    }
    private val airPlayScanPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val needed = BleBeaconScanner.requiredPermissions()
        if (needed.none { result.containsKey(it) }) {
            airPlayScanAsked = false
            requestAirPlayScanPermission()
            return@registerForActivityResult
        }
        if (airPlaySenderAvailable(Build.VERSION.SDK_INT) && BleBeaconScanner.hasPermission(this)) {
            airPlayFinder?.refresh()
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val bound = (binder as? SessionService.LocalBinder)?.service() ?: return
            service = bound
            bound.listener = { snapshot -> runOnUiThread { render(snapshot) } }
            bound.syncFlash = { durationMs -> runOnUiThread { showSyncFlash(durationMs) } }
            if (exitPending) {
                exitPending = false
                finishExit(bound)
                return
            }
            val snapshot = bound.snapshot()
            if (snapshot.cameraBlocked) {
                latest = snapshot
                showCameraGate(snapshot.cameraFault)
                return
            }
            attachPreview()
            bound.airPlayPin = { name, answer -> askAirPlaySecret(name, pin = true, answer) }
            bound.airPlayPassword = { name, answer -> askAirPlaySecret(name, pin = false, answer) }
            bound.airPlayFailed = {
                pendingAirPlayId = null
                stopAirPlayPump()
                if (selectedReceiver.kind == ReceiverKind.AirPlay) {
                    selectedReceiver = phoneReceiver()
                    Toast.makeText(this@MainActivity, S("The receiver did not start."), Toast.LENGTH_LONG).show()
                    refreshOutput()
                }
            }
            bound.airPlayStarted = { refreshOutput() }
            bound.dlnaFailed = {
                pendingDlnaId = null
                stopAirPlayPump()
                if (selectedReceiver.kind == ReceiverKind.Dlna) {
                    selectedReceiver = phoneReceiver()
                    Toast.makeText(this@MainActivity, S("The TV could not play it."), Toast.LENGTH_LONG).show()
                    refreshOutput()
                }
            }
            bound.dlnaStarted = { refreshOutput() }
            restoreAirPlayChoice()
            restoreDlnaChoice()
            tryStartPendingAirPlay()
            tryStartPendingDlna()
            refreshOutput()
            render(bound.snapshot())
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service?.listener = null
            service?.syncFlash = null
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ContextCompat.registerReceiver(
            this,
            usbPermissionReceiver,
            IntentFilter(USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        app().addVisibilityListener(appVisibility)
        val preview = findViewById<PreviewView>(R.id.preview)
        preview.scaleType = PreviewView.ScaleType.FIT_CENTER
        preview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        wireControls()
        padForSystemBars(findViewById(R.id.overlay))
        findViewById<View>(R.id.root).setOnTouchListener { _, event -> onRootTouch(event) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (castStopArmed) return
                val dialog = castDialog
                if (dialog != null && dialog.isShowing) {
                    if (castDialogCancelable) dialog.cancel()
                    return
                }
                if (gateVisible()) {
                    beginLeave(LeaveKind.Gate)
                    return
                }
                val phase = service?.snapshot()?.phase
                if (phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing) {
                    moveTaskToBack(true)
                } else {
                    beginLeave(LeaveKind.Back)
                }
            }
        })
        applyOrientation()
        hideBars()
        findViewById<View>(R.id.root).viewTreeObserver.addOnGlobalLayoutListener(fitPreview)
        displayManager().registerDisplayListener(displayListener, handler)
        mediaRouter().addCallback(
            MediaRouter.ROUTE_TYPE_LIVE_VIDEO,
            routeCallback,
            MediaRouter.CALLBACK_FLAG_UNFILTERED_EVENTS,
        )
        if (!store.manualSeen) {
            manualLauncher.launch(Intent(this, ManualActivity::class.java))
        } else {
            requestNeededPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        if (sessionAllowed) ensureSession()
        startAirPlayFinder()
        startDlnaFinder()
        if (airPlaySenderAvailable(Build.VERSION.SDK_INT) && BleBeaconScanner.hasPermission(this)) {
            airPlayFinder?.refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        watchLocation()
        applyOrientation()
        hideBars()
        if (gateVisible()) {
            // addCallback does not report the route already selected, and this return
            // skips refreshOutput, so the fault screen would otherwise leave on a stale fact.
            publishOutput(remoteOnly = true)
            if (hasCamera() && !cameraUnusable()) {
                hideCameraGate()
                requestNeededPermissions()
            } else {
                showCameraGate()
            }
            return
        }
        applyRecordEnabled(latest?.phase ?: Phase.Preview)
        fitPhonePreview()
        val overlay = findViewById<View>(R.id.overlay)
        if (overlay != null && overlay.visibility == View.VISIBLE) scheduleHide()
        service?.applyCameraSettings()
        service?.updateRotation(displayRotation())
        restoreAirPlayChoice()
        restoreDlnaChoice()
        refreshOutput()
        if (presentation != null) startPump()
        if (selectedReceiver.kind == ReceiverKind.AirPlay || selectedReceiver.kind == ReceiverKind.Dlna) {
            startAirPlayPump()
        }
        service?.refreshAirPlayAudio()
        service?.refreshDlnaAudio()
        val fresh = service?.snapshot()
        if (fresh != null && fresh.directPreview) render(fresh) else latest?.let { render(it) }
    }

    override fun onPause() {
        resumed = false
        stopLocation()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    override fun onStop() {
        service?.noteOutput(outputKeepsCamera(facts))
        stopAirPlayPump()
        if (!leaving) unbindSession()
        app().session()?.noteAirPlayPhoneCopy(false)
        handler.removeCallbacks(hideFlash)
        findViewById<View>(R.id.sync_flash)?.visibility = View.GONE
        super.onStop()
    }

    override fun onDestroy() {
        castStopArmed = false
        handler.removeCallbacks(castStopTimeout)
        dismissCastDialog()
        dismissCameraDialog()
        stopPump()
        stopAirPlayPump()
        service?.noteAirPlayPhoneCopy(false)
        app().session()?.noteAirPlayPhoneCopy(false)
        closePresentation()
        airPlayFinder?.stop()
        airPlayFinder = null
        dlnaFinder?.stop()
        dlnaFinder = null
        val root = findViewById<View>(R.id.root)
        if (root != null) root.viewTreeObserver.removeOnGlobalLayoutListener(fitPreview)
        displayManager().unregisterDisplayListener(displayListener)
        mediaRouter().removeCallback(routeCallback)
        app().removeVisibilityListener(appVisibility)
        try {
            unregisterReceiver(usbPermissionReceiver)
        } catch (_: Exception) {
        }
        val liveAirPlay = facts.airPlayLive || app().session()?.airPlayShowing() == true
        val liveDlna = facts.dlnaLive || app().session()?.dlnaShowing() == true
        val stayFacts = facts.copy(
            airPlayLive = liveAirPlay || facts.airPlayLive,
            dlnaLive = liveDlna || facts.dlnaLive,
        )
        if (liveAirPlay || liveDlna) app().session()?.holdAirPlayPreview()
        if (isFinishing && !sessionStaysUp(currentPhase(), stayFacts)) {
            stopService(Intent(this, SessionService::class.java))
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        service?.updateRotation(displayRotation())
        fitPhonePreview()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> VolumeKey.Up
            KeyEvent.KEYCODE_VOLUME_DOWN -> VolumeKey.Down
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) {
                volumeKeys.onDown(key, event.eventTime)
                val at = event.downTime + 500
                handler.postAtTime({ applyVolume(volumeKeys.onClock(SystemClock.uptimeMillis())) }, at)
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            applyVolume(volumeKeys.onUp(key, event.eventTime))
            val at = event.eventTime + 300
            handler.postAtTime({ applyVolume(volumeKeys.onClock(SystemClock.uptimeMillis())) }, at)
            return true
        }
        return true
    }

    private fun wireControls() {
        val record = findViewById<ImageButton>(R.id.record)
        val stop = findViewById<ImageButton>(R.id.stop)
        val white = ColorStateList.valueOf(Color.WHITE)
        record.imageTintList = white
        stop.imageTintList = white
        record.setOnClickListener {
            when (latest?.phase) {
                Phase.Preview -> service?.startRecording()
                Phase.Recording -> service?.pause()
                Phase.Paused -> service?.resume()
                else -> Unit
            }
            bumpOverlay()
        }
        stop.contentDescription = S("Stop")
        stop.setOnClickListener {
            service?.stopRecording()
            bumpOverlay()
        }
        showRecordButton(Phase.Preview)
        compact(findViewById(R.id.zoom_out_fast)).apply {
            text = S("--")
            setOnClickListener { zoomBy(sixth = true, zoomIn = false) }
        }
        compact(findViewById(R.id.zoom_out)).apply {
            text = S("-")
            setOnClickListener { zoomBy(sixth = false, zoomIn = false) }
        }
        compact(findViewById(R.id.zoom_in)).apply {
            text = S("+")
            setOnClickListener { zoomBy(sixth = false, zoomIn = true) }
        }
        compact(findViewById(R.id.zoom_in_fast)).apply {
            text = S("++")
            setOnClickListener { zoomBy(sixth = true, zoomIn = true) }
        }
        compact(findViewById(R.id.facing)).setOnClickListener {
            val snapshot = latest
            if (store.advancedCameras && snapshot != null && currentPicker(snapshot).isNotEmpty()) {
                onAdvancedCameraButton(snapshot)
            } else {
                switchFacing()
            }
            bumpOverlay()
        }
        compact(findViewById(R.id.display)).apply {
            text = S("Cast")
            setOnClickListener {
                bumpOverlay()
                openReceiverPicker()
            }
        }
        compact(findViewById(R.id.settings)).apply {
            text = S("Settings")
            setOnClickListener {
                bumpOverlay()
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }
        compact(findViewById(R.id.help)).apply {
            text = S("Help")
            setOnClickListener {
                bumpOverlay()
                startActivity(Intent(this@MainActivity, HelpActivity::class.java))
            }
        }
        compact(findViewById(R.id.about)).apply {
            text = S("About")
            setOnClickListener {
                bumpOverlay()
                startActivity(Intent(this@MainActivity, AboutActivity::class.java))
            }
        }
        compact(findViewById(R.id.exit)).apply {
            text = S("Exit")
            setOnClickListener { beginLeave(LeaveKind.Overlay) }
        }
        findViewById<Button>(R.id.camera_allow).apply {
            isAllCaps = false
            setOnClickListener { onCameraAllow() }
        }
        findViewById<Button>(R.id.camera_exit).apply {
            isAllCaps = false
            text = S("Exit")
            setOnClickListener { beginLeave(LeaveKind.Gate) }
        }
    }

    private fun compact(button: MaterialButton): MaterialButton {
        button.minWidth = 0
        button.minimumWidth = 0
        button.minHeight = 0
        button.minimumHeight = 0
        val density = resources.displayMetrics.density
        button.insetTop = (2 * density).toInt()
        button.insetBottom = (2 * density).toInt()
        button.isAllCaps = false
        button.setSingleLine(true)
        button.ellipsize = TextUtils.TruncateAt.END
        button.textSize = 13f
        val pad = (1 * density).toInt()
        button.setPadding(pad, 0, pad, 0)
        return button
    }

    /** ++ and -- are one sixth. + and - are one crop pixel. */
    private fun zoomBy(sixth: Boolean, zoomIn: Boolean) {
        pinchIn = zoomIn
        if (sixth) service?.stepSixth(zoomIn) else service?.stepOnePixel(zoomIn)
        latest?.let { showHint(it) }
        bumpOverlay()
    }

    private fun lensCirclesAllowed(snapshot: SessionSnapshot): Boolean {
        if (isUsbCameraId(snapshot.activeId)) return false
        if (!store.advancedCameras) return true
        if (!store.rearLensesAsOne) return false
        return !snapshot.activeFront
    }

    private fun currentPicker(snapshot: SessionSnapshot): List<PickerEntry> {
        val reported = snapshot.lenses.map {
            BuiltInLens(it.id, it.front, it.intrinsic, it.focalMm, it.physicalIds)
        }
        val described = snapshot.described.associate {
            it.id to BuiltInLens(it.id, it.front, it.intrinsic, it.focalMm, it.physicalIds)
        }
        val openable = if (snapshot.openableIds.isEmpty()) {
            reported.map { it.id }.filter { it.isNotEmpty() }.toSet()
        } else {
            snapshot.openableIds
        }
        val eachLens = store.advancedCameras && !store.rearLensesAsOne
        val entries = pickerEntries(
            reported,
            openable,
            described,
            rearAsOne = !eachLens,
            rearIntrinsic = store.rearIntrinsic,
        )
        val bindable = if (eachLens) {
            openable
        } else {
            reported.map { it.id }.filter { it.isNotEmpty() }.toSet()
        }
        val shown = shownCameras(entries, bindable)
        if (!store.advancedCameras) return shown
        val usb = snapshot.usbCameras.map { camera ->
            PickerEntry(
                camera.id,
                front = false,
                intrinsic = 1f,
                focalMm = null,
                rearKind = null,
                grouped = false,
                externalName = camera.productName,
            )
        }
        return shown + usb
    }

    private fun onAdvancedCameraButton(snapshot: SessionSnapshot) {
        val entries = currentPicker(snapshot)
        if (entries.isEmpty()) return
        val tap = onCameraTap(store.cameraPick, entries, snapshot.activeId)
        if (tap.openList) {
            showCameraList(entries)
            return
        }
        val id = tap.nextId ?: return
        pickCamera(id)
    }

    private fun showCameraList(entries: List<PickerEntry>) {
        dismissCameraDialog()
        val labels = entries.map { cameraLabel(it) }.toTypedArray()
        cameraDialog = MaterialAlertDialogBuilder(this)
            .setTitle(S("Cameras"))
            .setItems(labels) { _, which ->
                val id = entries.getOrNull(which)?.id ?: return@setItems
                pickCamera(id)
                bumpOverlay()
            }
            .show()
    }

    private fun pickCamera(id: String) {
        if (!isUsbCameraId(id)) {
            service?.selectCamera(id, breakSpan = true)
            return
        }
        if (!store.advancedCameras) return
        if (usbPermissionGranted(this, id)) {
            service?.selectCamera(id, breakSpan = true)
            return
        }
        val manager = getSystemService(UsbManager::class.java) ?: return
        val device = manager.deviceList.values.firstOrNull { it.deviceName == usbDeviceName(id) } ?: return
        pendingUsbId = id
        val flags = if (Build.VERSION.SDK_INT >= 31) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pending = PendingIntent.getBroadcast(
            this,
            0,
            Intent(USB_PERMISSION).setPackage(packageName),
            flags,
        )
        manager.requestPermission(device, pending)
    }

    private var pendingUsbId: String? = null

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != USB_PERMISSION) return
            val id = pendingUsbId
            pendingUsbId = null
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (!granted || id == null) return
            if (!store.advancedCameras) return
            service?.selectCamera(id, breakSpan = true)
            bumpOverlay()
        }
    }

    private fun dismissCameraDialog() {
        val dialog = cameraDialog ?: return
        cameraDialog = null
        try {
            dialog.dismiss()
        } catch (_: Exception) {
        }
    }

    private fun switchFacing() {
        val snapshot = latest ?: return
        val front = snapshot.lenses.firstOrNull { it.front }
        val backs = snapshot.lenses.filter { !it.front }
        if (snapshot.activeFront) {
            val want = SettingsStore(this).rearIntrinsic
            val target = backs.minByOrNull { abs(it.intrinsic - want) } ?: return
            service?.selectLens(false, target.intrinsic, breakSpan = true)
        } else if (front != null) {
            service?.selectLens(true, front.intrinsic, breakSpan = true)
        }
    }

    private fun showRecordButton(phase: Phase) {
        val record = findViewById<ImageButton>(R.id.record)
        val pausing = phase == Phase.Recording
        record.setImageResource(if (pausing) R.drawable.ic_pause else R.drawable.ic_record)
        record.contentDescription = if (pausing) S("Pause") else S("Record")
        applyRecordEnabled(phase)
    }

    private fun applyRecordEnabled(phase: Phase) {
        val record = findViewById<ImageButton>(R.id.record) ?: return
        val stop = findViewById<ImageButton>(R.id.stop) ?: return
        val blocked = storageDeniesRecording(Build.VERSION.SDK_INT, writeStorageGranted())
        val recording = phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing
        record.isEnabled = !blocked &&
            (phase == Phase.Preview || phase == Phase.Recording || phase == Phase.Paused)
        stop.isEnabled = if (blocked) recording else phase == Phase.Recording || phase == Phase.Paused
        val recordAlpha = if (record.isEnabled) 255 else 80
        val stopAlpha = if (stop.isEnabled) 255 else 80
        record.imageAlpha = recordAlpha
        stop.imageAlpha = stopAlpha
    }

    private fun requestNeededPermissions() {
        if (!hasCamera()) {
            if (cameraOpenSettings()) {
                showCameraGate()
                return
            }
            awaitingCamera = true
            cameraPermissionInFlight = true
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
            return
        }
        val missing = optionalPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            onPermissions()
        } else {
            cameraPermissionInFlight = true
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun onPermissions() {
        if (!hasCamera() || cameraUnusable()) {
            sessionAllowed = false
            showCameraGate()
            return
        }
        sessionAllowed = true
        hideCameraGate()
        ensureSession()
        maybeWarnStorage()
        maybeWarnNotifications()
        maybeShowCameraTip()
        if (airPlayFinder != null) requestAirPlayScanPermission()
    }

    private fun onCameraAllow() {
        if (cameraOpenSettings()) {
            openAppSettings()
            return
        }
        if (!hasCamera()) {
            awaitingCamera = true
            cameraPermissionInFlight = true
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
            return
        }
        hideCameraGate()
        sessionAllowed = true
        ensureSession()
    }

    private fun showCameraGate(reported: CameraOpenFault? = null) {
        val gate = findViewById<View>(R.id.camera_gate) ?: return
        val fresh = gate.visibility != View.VISIBLE
        sessionAllowed = false
        gate.visibility = View.VISIBLE
        val text = findViewById<TextView>(R.id.camera_denied_text)
        val allow = findViewById<Button>(R.id.camera_allow)
        if (!hasCamera()) {
            text.text = cameraAccessSentence()
            allow.visibility = View.VISIBLE
            allow.text = if (cameraOpenSettings()) S("Open settings") else S("Allow camera")
        } else {
            val fault = localCameraFault() ?: reported ?: CameraOpenFault.CouldNotOpen
            text.text = cameraOpenFaultSentence(fault)
            allow.visibility = View.GONE
        }
        if (fresh) handler.post { if (gateVisible()) releaseSession() }
        applyOrangeDot()
    }

    private fun hideCameraGate() {
        findViewById<View>(R.id.camera_gate)?.visibility = View.GONE
        applyOrangeDot()
    }

    private fun gateVisible(): Boolean =
        findViewById<View>(R.id.camera_gate)?.visibility == View.VISIBLE

    private fun exitFromGate() {
        releaseSession()
        finishAndRemoveTask()
    }

    private fun maybeWarnStorage() {
        if (storageWarned) return
        if (!storageDeniesRecording(Build.VERSION.SDK_INT, writeStorageGranted())) return
        storageWarned = true
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage(S("Storage access was denied, so recording is unavailable. The preview still works."))
            .setPositiveButton(S("Continue"), null)
            .setCancelable(false)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isAllCaps = false
    }

    private fun maybeWarnNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return
        val prefs = SettingsStore(this)
        if (prefs.noteWarned) return
        prefs.noteWarned = true
        Toast.makeText(
            this,
            S("The notification's Pause, Resume, and Stop actions are unavailable."),
            Toast.LENGTH_LONG,
        ).show()
    }

    private fun maybeShowCameraTip() {
        if (tipShowing || isFinishing) return
        if (SettingsStore(this).cameraTipSeen) return
        tipShowing = true
        MaterialAlertDialogBuilder(this)
            .setMessage(S("The controls stay open only when the leftover is still one column. Otherwise a double-tap shows them. Help has the rest."))
            .setPositiveButton(S("Close")) { _, _ ->
                val prefs = SettingsStore(this)
                prefs.cameraTipSeen = true
                if (!prefs.cameraTipSeen) tipShowing = false else tipShowing = false
            }
            .setCancelable(false)
            .show()
    }

    private fun bindSession() {
        if (serviceBound) return
        bindService(Intent(this, SessionService::class.java), connection, BIND_AUTO_CREATE)
        serviceBound = true
    }

    private fun unbindSession() {
        if (!serviceBound) return
        service?.listener = null
        service?.syncFlash = null
        try {
            unbindService(connection)
        } catch (_: Exception) {
        }
        service = null
        serviceBound = false
    }

    private enum class LeaveKind { Overlay, Back, Gate }

    private fun beginLeave(kind: LeaveKind) {
        if (leaving || castStopArmed) return
        val dialog = castDialog
        if (dialog != null && dialog.isShowing) return
        if (kind == LeaveKind.Gate) publishOutput(remoteOnly = true)
        if (!exitShouldAsk(facts)) {
            when (kind) {
                LeaveKind.Overlay -> exitApp()
                LeaveKind.Back -> finish()
                LeaveKind.Gate -> exitFromGate()
            }
            return
        }
        askStopCast(kind)
    }

    private fun askStopCast(kind: LeaveKind) {
        castLeave = kind
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage(S("Stop casting before leaving?"))
            .setPositiveButton(S("Stop casting")) { _, _ ->
                dismissCastDialog()
                stopCastThenLeave(kind)
            }
            .setNegativeButton(S("Keep casting")) { _, _ ->
                dismissCastDialog()
                commitLeave(kind)
            }
            .setOnCancelListener { castDialog = null }
            .create()
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnShowListener {
            val stop = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val keep = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            stop.isAllCaps = false
            keep.isAllCaps = false
            stop.isFocusableInTouchMode = true
            if (Build.VERSION.SDK_INT >= 26) stop.isFocusedByDefault = true
            stop.post { stop.requestFocus() }
        }
        castDialogCancelable = true
        castDialog = dialog
        dialog.show()
    }

    private fun stopCastThenLeave(kind: LeaveKind) {
        castLeave = kind
        castStopArmed = true
        handler.postDelayed(castStopTimeout, 1_000L)
        val router = mediaRouter()
        try {
            router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO, router.defaultRoute)
        } catch (_: Exception) {
        }
        pendingAirPlayId = null
        pendingDlnaId = null
        service?.stopAirPlay()
        service?.stopDlna()
        stopAirPlayPump()
        selectedReceiver = phoneReceiver()
    }

    private fun settleCastStop() {
        if (!castStopArmed) return
        castStopArmed = false
        handler.removeCallbacks(castStopTimeout)
        publishOutput()
        val kind = castLeave ?: return
        when (exitFollowUp(facts)) {
            ExitFollowUp.Leave -> commitLeave(kind)
            ExitFollowUp.Acknowledge -> showCastContinuing(kind)
        }
    }

    private fun showCastContinuing(kind: LeaveKind) {
        if (isFinishing) return
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage(S("The cast is continuing."))
            .setPositiveButton(S("OK")) { _, _ ->
                dismissCastDialog()
                commitLeave(kind)
            }
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isAllCaps = false
        }
        castDialogCancelable = false
        castDialog = dialog
        dialog.show()
    }

    private fun commitLeave(kind: LeaveKind) {
        dismissCastDialog()
        castStopArmed = false
        handler.removeCallbacks(castStopTimeout)
        finishRemovesTask = kind == LeaveKind.Gate
        exitApp()
    }

    private fun dismissCastDialog() {
        val dialog = castDialog ?: return
        castDialog = null
        try {
            dialog.setOnCancelListener(null)
            dialog.dismiss()
        } catch (_: Exception) {
        }
    }

    private fun exitApp() {
        if (leaving) return
        leaving = true
        handler.removeCallbacks(hideOverlay)
        val bound = service
        if (bound != null) {
            finishExit(bound)
            return
        }
        exitPending = true
        if (serviceBound) return
        val connected = bindService(Intent(this, SessionService::class.java), connection, 0)
        if (!connected) {
            exitPending = false
            closeAfterExit()
            return
        }
        serviceBound = true
    }

    /** Saves an open movie, then leaves. Keep leaves a live AirPlay session up. */
    private fun finishExit(bound: SessionService) {
        bound.shutdown {
            val keepAirPlay = bound.airPlayShowing()
            val keepDlna = bound.dlnaShowing()
            unbindSession()
            if (keepAirPlay || keepDlna) {
                bound.noteOutput(true)
                bound.noteAirPlayPhoneCopy(false)
            } else {
                stopService(Intent(this, SessionService::class.java))
            }
            closeAfterExit()
        }
    }

    private fun closeAfterExit() {
        if (finishRemovesTask) finishAndRemoveTask() else finish()
    }

    private val hideFlash = Runnable {
        findViewById<View>(R.id.sync_flash)?.visibility = View.GONE
    }

    private fun showSyncFlash(durationMs: Long) {
        val flash = findViewById<View>(R.id.sync_flash) ?: return
        flash.visibility = View.VISIBLE
        handler.removeCallbacks(hideFlash)
        handler.postDelayed(hideFlash, durationMs.coerceAtLeast(1L))
    }

    private fun attachPreview() {
        val preview = findViewById<PreviewView>(R.id.preview)
        service?.ensurePreview(preview.surfaceProvider, displayRotation())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun render(snapshot: SessionSnapshot) {
        latest = snapshot
        val state = findViewById<TextView>(R.id.state_text)
        val showFailure = snapshot.saveFailed &&
            snapshot.phase != Phase.Recording &&
            snapshot.phase != Phase.Paused &&
            snapshot.phase != Phase.Finalizing
        val status = if (showFailure) {
            S("The recording could not be saved.")
        } else if (snapshot.phase == Phase.Finalizing) {
            S("Saving the recording.")
        } else {
            ""
        }
        state.text = status
        state.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE
        if (snapshot.frameWidth != laidFrameW || snapshot.frameHeight != laidFrameH) {
            laidFrameW = snapshot.frameWidth
            laidFrameH = snapshot.frameHeight
            fitPhonePreview()
        }
        showRecordButton(snapshot.phase)
        if (snapshot.cameraBlocked) showCameraGate(snapshot.cameraFault)
        val activityBlank = SettingsStore(this).blankPreviewOnPause
        val serviceBlank = service?.blankPreviewOnPause() ?: activityBlank
        val blank = blankScreen(snapshot.phase == Phase.Paused, activityBlank && serviceBlank, facts.presentationShowing)
        findViewById<View>(R.id.blackout).visibility = if (blank == BlankScreen.Phone) View.VISIBLE else View.GONE
        presentation?.setBlank(blank == BlankScreen.Presentation)
        findViewById<TextView>(R.id.output_text).text = outputLabel()
        applyOrangeDot()
        if (snapshot.phase == Phase.Idle) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        findViewById<LinearProgressIndicator>(R.id.zoom).progress =
            (snapshot.linearZoom * 1000f).toInt().coerceIn(0, 1000)
        val facing = findViewById<Button>(R.id.facing)
        val front = snapshot.lenses.firstOrNull { it.front }
        val backs = snapshot.lenses.filter { !it.front }
        val advanced = store.advancedCameras
        val picker = if (advanced) currentPicker(snapshot) else emptyList()
        if (advanced) {
            if (lensSignature != "advanced") {
                lensSignature = "advanced"
                val row = findViewById<LinearLayout>(R.id.lenses)
                row.removeAllViews()
                row.visibility = View.GONE
            }
            val current = picker.firstOrNull { it.id.isNotEmpty() && it.id == snapshot.activeId }
                ?: picker.firstOrNull { it.front == snapshot.activeFront }
            if (current != null) {
                facing.text = cameraLabel(current)
                facing.isEnabled = picker.size > 1
            } else if (snapshot.activeFront) {
                facing.text = S("Back")
                facing.isEnabled = backs.isNotEmpty()
            } else {
                facing.text = S("Front")
                facing.isEnabled = front != null
            }
        } else {
            if (snapshot.activeFront) {
                facing.text = S("Back")
                facing.isEnabled = backs.isNotEmpty()
            } else {
                facing.text = S("Front")
                facing.isEnabled = front != null
            }
            val signature = snapshot.lenses.joinToString { "${it.front}:${it.intrinsic}:${it.label}" }
            if (signature != lensSignature) {
                lensSignature = signature
                val row = findViewById<LinearLayout>(R.id.lenses)
                row.visibility = View.VISIBLE
                row.removeAllViews()
                if (backs.size > 1) {
                    for (choice in backs) {
                        val lensButton = layoutInflater.inflate(
                            R.layout.item_overlay_lens_button,
                            row,
                            false,
                        ) as MaterialButton
                        row.addView(compact(lensButton).apply {
                            text = choice.label
                            setOnClickListener {
                                service?.selectLens(choice.front, choice.intrinsic, breakSpan = true)
                                bumpOverlay()
                            }
                        })
                    }
                }
            }
        }
        val note = snapshot.message
        if (note == null) {
            lastToast = null
        } else if (note != lastToast) {
            lastToast = note
            Toast.makeText(this, note, Toast.LENGTH_LONG).show()
        }
        showHint(snapshot)
        applyOrientation()
        val recording = snapshot.showingTake ||
            snapshot.phase == Phase.Recording ||
            snapshot.phase == Phase.Paused ||
            snapshot.phase == Phase.Finalizing
        if (recording) {
            syncDirectPreview(snapshot)
            syncTakePreview(snapshot)
        } else {
            syncTakePreview(snapshot)
            syncDirectPreview(snapshot)
        }
    }

    private fun showHint(snapshot: SessionSnapshot) {
        if (!lensCirclesAllowed(snapshot)) {
            findViewById<View>(R.id.hint_wider).visibility = View.GONE
            findViewById<View>(R.id.hint_longer).visibility = View.GONE
            return
        }
        val longer = snapshot.lenses.filter { !it.front && it.intrinsic > snapshot.activeIntrinsic + 0.05f }
            .minByOrNull { it.intrinsic }?.intrinsic
        val wider = snapshot.lenses.filter { !it.front && it.intrinsic < snapshot.activeIntrinsic - 0.05f }
            .maxByOrNull { it.intrinsic }?.intrinsic
        val edge = lensEdge(
            snapshot.zoomRatio,
            snapshot.minZoom,
            snapshot.maxZoom,
            snapshot.activeIntrinsic,
            wider,
            longer,
            pinchIn,
        )
        val widerView = findViewById<View>(R.id.hint_wider)
        val longerView = findViewById<View>(R.id.hint_longer)
        widerView.visibility = if (edge == LensEdge.Wider) View.VISIBLE else View.GONE
        longerView.visibility = if (edge == LensEdge.Longer) View.VISIBLE else View.GONE
        val shown = if (edge == LensEdge.Wider) widerView else if (edge == LensEdge.Longer) longerView else null
        if (shown != null) {
            shown.alpha = 1f
            shown.animate().cancel()
            shown.animate().alpha(0f).setStartDelay(3000).setDuration(400).withEndAction {
                shown.visibility = View.GONE
            }.start()
        }
    }

    private fun onRootTouch(event: MotionEvent): Boolean {
        val overlay = findViewById<View>(R.id.overlay)
        if (overlay.visibility == View.VISIBLE && touchInside(overlay, event)) return false
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> TouchAction.Down
            MotionEvent.ACTION_MOVE -> TouchAction.Move
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> TouchAction.Up
            MotionEvent.ACTION_CANCEL -> TouchAction.Cancel
            else -> return true
        }
        if (action == TouchAction.Down && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            pinchOrigin = latest?.zoomRatio ?: pinchOrigin
            pinchLive = true
        }
        if (action == TouchAction.Move) {
            for (index in 0 until event.pointerCount) {
                val point = TouchPoint(
                    event.getPointerId(index),
                    TouchAction.Move,
                    event.getX(index),
                    event.getY(index),
                    event.eventTime,
                )
                gestures.onTouch(point).forEach { applyGesture(it) }
            }
        } else {
            val index = event.actionIndex
            val point = TouchPoint(
                event.getPointerId(index),
                action,
                event.getX(index),
                event.getY(index),
                event.eventTime,
            )
            gestures.onTouch(point).forEach { applyGesture(it) }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pinchLive = false
            handler.postAtTime({
                gestures.onClock(SystemClock.uptimeMillis()).forEach { applyGesture(it) }
            }, event.eventTime + 300)
        }
        return true
    }

    private fun applyGesture(event: GestureEvent) {
        when (event) {
            is GestureEvent.Focus -> {
                val point = rootToPreview(event.x, event.y)
                if (latest?.thermal == true) {
                    val scaler = findViewById<View>(R.id.preview_scaler)
                    val w = scaler.width.coerceAtLeast(1)
                    val h = scaler.height.coerceAtLeast(1)
                    service?.moveThermalCrosshair(point.first / w, point.second / h)
                } else {
                    val preview = findViewById<PreviewView>(R.id.preview)
                    service?.focusAt(point.first, point.second, preview.meteringPointFactory)
                }
            }
            GestureEvent.ToggleOverlay -> toggleOverlay()
            is GestureEvent.Pinch -> {
                if (!pinchLive) {
                    pinchOrigin = latest?.zoomRatio ?: 1f
                    pinchLive = true
                }
                pinchIn = event.scale >= 1f
                service?.setZoomRatio(pinchOrigin * event.scale)
                latest?.let { showHint(it) }
            }
            is GestureEvent.SwitchLens -> {
                pinchIn = event.towardLonger
                service?.switchToward(event.towardLonger)
            }
        }
    }

    private fun applyVolume(action: VolumeAction?) {
        when (action) {
            null -> Unit
            VolumeAction.ZoomIn -> {
                pinchIn = true
                service?.stepOnePixel(true)
                latest?.let { showHint(it) }
            }
            VolumeAction.ZoomOut -> {
                pinchIn = false
                service?.stepOnePixel(false)
                latest?.let { showHint(it) }
            }
            VolumeAction.ToggleOverlay -> toggleOverlay()
            VolumeAction.StartOrPauseResume -> when (service?.snapshot()?.phase) {
                Phase.Preview -> if (!storageDeniesRecording(Build.VERSION.SDK_INT, writeStorageGranted())) {
                    service?.startRecording()
                }
                Phase.Recording -> service?.pause()
                Phase.Paused -> service?.resume()
                else -> Unit
            }
            VolumeAction.Stop -> {
                val phase = service?.snapshot()?.phase
                if (phase == Phase.Recording || phase == Phase.Paused) service?.stopRecording()
            }
        }
    }

    /** Full screen off, and the leftover band is at least one control column. */
    private fun controlsStay(): Boolean = bandHasRoom && !SettingsStore(this).fullScreen

    private fun toggleOverlay() {
        val overlay = findViewById<View>(R.id.overlay)
        if (controlsStay()) {
            overlay.visibility = View.VISIBLE
            handler.removeCallbacks(hideOverlay)
            return
        }
        if (overlay.visibility == View.VISIBLE) {
            overlay.visibility = View.GONE
            handler.removeCallbacks(hideOverlay)
        } else {
            overlay.visibility = View.VISIBLE
            scheduleHide()
        }
    }

    private fun bumpOverlay() {
        findViewById<View>(R.id.overlay).visibility = View.VISIBLE
        scheduleHide()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideOverlay)
        if (controlsStay()) {
            findViewById<View>(R.id.overlay)?.visibility = View.VISIBLE
            return
        }
        val prefs = SettingsStore(this)
        if (!prefs.overlayAutoHide) return
        val seconds = prefs.overlaySeconds.coerceAtLeast(1)
        handler.postDelayed(hideOverlay, seconds * 1000L)
    }

    private val hideOverlay = Runnable {
        if (controlsStay()) return@Runnable
        findViewById<View>(R.id.overlay)?.visibility = View.GONE
    }

    private fun applyOrientation() {
        val snap = latest
        val recording = snap?.phase == Phase.Recording || snap?.phase == Phase.Paused
        val live = orientationLive(
            recording,
            facts.presentationShowing,
            facts.airPlayLive,
            mirrorRouteUp(facts),
            resumed,
            facts.dlnaLive,
        )
        val next = activityOrientation(SettingsStore(this).orientationMode, live, externalLandscape())
        if (requestedOrientation != next) requestedOrientation = next
    }

    private fun externalLandscape(): Boolean? {
        val display = presentation?.display ?: return null
        val mode = modeOf(display) ?: return null
        return mode.width >= mode.height
    }

    private fun watchLocation() {
        ForegroundFix.foreground = true
        if (!SettingsStore(this).gpsInVideo) return
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(LocationManager::class.java) ?: return
        try {
            for (name in manager.getProviders(true)) {
                manager.requestLocationUpdates(name, 10_000L, 0f, fixListener, Looper.getMainLooper())
                val last = manager.getLastKnownLocation(name)
                if (last != null) ForegroundFix.update(last)
            }
        } catch (_: SecurityException) {
        }
    }

    private fun stopLocation() {
        ForegroundFix.foreground = false
        try {
            getSystemService(LocationManager::class.java)?.removeUpdates(fixListener)
        } catch (_: Exception) {
        }
    }

    private fun syncDirectPreview(snapshot: SessionSnapshot) {
        val view = findViewById<TextureView>(R.id.direct_preview) ?: return
        if (!snapshot.directPreview && !snapshot.usbPreview) {
            if (view.visibility != View.GONE) view.visibility = View.GONE
            return
        }
        if (!directListenerSet) {
            directListenerSet = true
            view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    latest?.let { syncDirectPreview(it) }
                }

                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    directEpoch = -1
                    latest?.let { syncDirectPreview(it) }
                }

                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    service?.attachDirectPreview(null, 0, 0)
                    directSurface?.release()
                    directSurface = null
                    directEpoch = -1
                    return true
                }

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
            }
        }
        if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
        val texture = view.surfaceTexture
        if (texture == null || view.width < 2 || view.height < 2) {
            view.post { latest?.let { syncDirectPreview(it) } }
            return
        }
        val w = view.width
        val h = view.height
        if (directSurface != null && w == directW && h == directH && snapshot.directEpoch == directEpoch) return
        texture.setDefaultBufferSize(w, h)
        val surface = Surface(texture)
        val previous = directSurface
        directSurface = surface
        directW = w
        directH = h
        directEpoch = snapshot.directEpoch
        if (snapshot.usbPreview) service?.attachUsbPreview(surface, w, h)
        else service?.attachDirectPreview(surface, w, h)
        if (previous != null && previous !== surface) previous.release()
    }

    private fun syncTakePreview(snapshot: SessionSnapshot) {
        if (!snapshot.showingTake) {
            if (takeSurface != null) {
                service?.attachPhoneSink(null)
                takeSurface?.release()
                takeSurface = null
                if (!snapshot.directPreview && !snapshot.usbPreview) attachPreview()
            }
            return
        }
        val preview = findViewById<PreviewView>(R.id.preview) ?: return
        val texture = findTexture(preview) ?: return
        val frame = if (snapshot.frameWidth > 0 && snapshot.frameHeight > 0) {
            FrameSize(snapshot.frameWidth, snapshot.frameHeight)
        } else {
            null
        }
        val cap = previewCapSize(SettingsStore(this).capPreviewToDisplay, facts.presentationShowing, presentationMode)
        val box = if (frame == null) null else cappedRecordingBox(frame, cap)
        val w = (box?.width ?: preview.width).coerceAtLeast(2)
        val h = (box?.height ?: preview.height).coerceAtLeast(2)
        if (takeSurface != null && w == takeSinkW && h == takeSinkH) return
        val buffer = texture.surfaceTexture ?: return
        buffer.setDefaultBufferSize(w, h)
        val surface = Surface(buffer)
        val previous = takeSurface
        takeSurface = surface
        takeSinkW = w
        takeSinkH = h
        service?.attachPhoneSink(PreviewSink(surface, w, h))
        previous?.release()
    }

    private fun findTexture(view: View): TextureView? {
        if (view is TextureView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val found = findTexture(view.getChildAt(index))
                if (found != null) return found
            }
        }
        return null
    }

    private fun hideBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun hasCamera(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun optionalPermissions(): List<String> {
        val list = ArrayList<String>()
        list.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= 28) list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        return list
    }

    private fun writeStorageGranted(): Boolean {
        if (Build.VERSION.SDK_INT > 28) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun cameraOpenSettings(): Boolean {
        if (hasCamera()) return false
        if (!SettingsStore(this).cameraAsked) return false
        return !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
    }

    private fun cameraUnusable(): Boolean = localCameraFault() != null

    /** Permission is not a fault. Administrator wins over an empty camera list. */
    private fun localCameraFault(): CameraOpenFault? {
        if (!hasCamera()) return null
        val policy = getSystemService(DevicePolicyManager::class.java)
        if (policy != null && policy.getCameraDisabled(null)) return CameraOpenFault.Administrator
        val manager = getSystemService(CameraManager::class.java) ?: return CameraOpenFault.CouldNotOpen
        return try {
            if (manager.cameraIdList.isEmpty()) CameraOpenFault.NoCamera else null
        } catch (_: Exception) {
            CameraOpenFault.CouldNotOpen
        }
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        intent.data = Uri.fromParts("package", packageName, null)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun app(): CameraCastApp = application as CameraCastApp

    private fun currentPhase(): Phase = service?.snapshot()?.phase ?: latest?.phase ?: Phase.Idle

    private fun ensureSession() {
        if (!sessionAllowed || !hasCamera() || gateVisible()) return
        SessionService.start(this)
        bindSession()
    }

    private fun releaseSession() {
        if (sessionStaysUp(currentPhase(), facts)) return
        unbindSession()
        app().session()?.onAppBackground()
        stopService(Intent(this, SessionService::class.java))
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int =
        if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_0
        else windowManager.defaultDisplay.rotation

    private fun touchInside(view: View, event: MotionEvent): Boolean {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val x = event.rawX
        val y = event.rawY
        return x >= location[0] && x <= location[0] + view.width && y >= location[1] && y <= location[1] + view.height
    }

    private val fitPreview = ViewTreeObserver.OnGlobalLayoutListener { fitPhonePreview() }

    private fun fitPhonePreview() {
        val root = findViewById<View>(R.id.root) ?: return
        val scaler = findViewById<View>(R.id.preview_scaler) ?: return
        val overlay = findViewById<View>(R.id.overlay) ?: return
        val fullW = root.width
        val fullH = root.height
        if (fullW == 0 || fullH == 0) return
        val column = resources.getDimensionPixelSize(R.dimen.overlay_column)
        val landscape = fullW >= fullH
        val fullScreen = SettingsStore(this).fullScreen
        val picture = pictureRect(fullW, fullH, previewAspect(landscape))
        val params = scaler.layoutParams as FrameLayout.LayoutParams
        val width = picture.width().coerceAtLeast(1)
        val height = picture.height().coerceAtLeast(1)
        val gravity = Gravity.START or Gravity.TOP
        if (params.width != width || params.height != height || params.gravity != gravity ||
            params.leftMargin != picture.left || params.topMargin != picture.top ||
            params.rightMargin != 0 || params.bottomMargin != 0
        ) {
            params.width = width
            params.height = height
            params.gravity = gravity
            params.setMargins(picture.left, picture.top, 0, 0)
            scaler.layoutParams = params
        }
        scaler.pivotX = 0f
        scaler.pivotY = 0f
        scaler.scaleX = 1f
        scaler.scaleY = 1f
        scaler.translationX = 0f
        scaler.translationY = 0f
        placeOverlay(overlay, fullW, fullH, picture, column, landscape, fullScreen)
        placeOrangeDot(picture)
        val wider = findViewById<View>(R.id.hint_wider)
        val longer = findViewById<View>(R.id.hint_longer)
        wider.translationX = picture.left.toFloat()
        longer.translationX = (picture.right - fullW).toFloat()
        val shiftY = picture.exactCenterY() - fullH / 2f
        wider.translationY = shiftY
        longer.translationY = shiftY
        findViewById<View>(R.id.camera_gate_box)?.let { box ->
            val maxW = resources.getDimensionPixelSize(R.dimen.camera_gate_max_width)
            val pad = resources.getDimensionPixelSize(R.dimen.camera_gate_padding)
            val targetW = (fullW - pad * 2).coerceAtLeast(1).coerceAtMost(maxW)
            val boxLp = box.layoutParams
            if (boxLp.width != targetW) {
                boxLp.width = targetW
                box.layoutParams = boxLp
            }
        }
    }

    private fun previewAspect(landscape: Boolean): Float {
        val frameW = latest?.frameWidth ?: 0
        val frameH = latest?.frameHeight ?: 0
        if (frameW > 0 && frameH > 0) return frameW.toFloat() / frameH.toFloat()
        val wide = 16f / 9f
        return if (landscape) wide else 1f / wide
    }

    private fun pictureRect(fullW: Int, fullH: Int, aspect: Float): Rect {
        val framed = framedPicture(fullW, fullH, aspect)
        return Rect(framed.left, framed.top, framed.right, framed.bottom)
    }

    private fun placeOrangeDot(picture: Rect) {
        val dot = findViewById<View>(R.id.orange_dot) ?: return
        val inset = resources.getDimensionPixelSize(R.dimen.orange_dot_inset)
        val size = resources.getDimensionPixelSize(R.dimen.orange_dot)
        val lp = dot.layoutParams as FrameLayout.LayoutParams
        val left = picture.left + inset
        val top = picture.top + inset
        val gravity = Gravity.TOP or Gravity.LEFT
        if (lp.width != size || lp.height != size || lp.gravity != gravity ||
            lp.leftMargin != left || lp.topMargin != top
        ) {
            lp.width = size
            lp.height = size
            lp.gravity = gravity
            lp.setMargins(left, top, 0, 0)
            dot.layoutParams = lp
        }
        dotPlaced = true
        applyOrangeDot()
    }

    private fun applyOrangeDot() {
        val dot = findViewById<View>(R.id.orange_dot) ?: return
        if (!dotPlaced) {
            dot.visibility = View.GONE
            return
        }
        val phase = latest?.phase ?: Phase.Preview
        val lit = !gateVisible() && orientationLive(
            phase == Phase.Recording || phase == Phase.Paused,
            facts.presentationShowing,
            facts.airPlayLive,
            mirrorRouteUp(facts),
            app().isForeground(),
            facts.dlnaLive,
        )
        dot.visibility = if (lit) View.VISIBLE else View.GONE
    }

    private fun placeOverlay(
        overlay: View,
        fullW: Int,
        fullH: Int,
        picture: Rect,
        column: Int,
        landscape: Boolean,
        fullScreen: Boolean,
    ) {
        val lp = overlay.layoutParams as FrameLayout.LayoutParams
        val gravity = if (landscape) Gravity.START or Gravity.TOP else Gravity.BOTTOM or Gravity.START
        val framed = PictureRect(picture.left, picture.top, picture.right, picture.bottom)
        val room = controlsStayOpen(fullW, fullH, framed, column, fullScreen)
        // A usable leftover is the band. Anything smaller is one column on top, not the whole screen.
        val width: Int
        val height: Int
        if (!room) {
            width = column
            height = if (landscape) ViewGroup.LayoutParams.MATCH_PARENT else (fullH * 3) / 5
        } else if (landscape) {
            width = picture.left.coerceAtLeast(column)
            height = ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            width = fullW.coerceAtLeast(1)
            height = (fullH - picture.bottom).coerceAtLeast(column)
        }
        if (lp.width != width || lp.height != height || lp.gravity != gravity ||
            lp.leftMargin != 0 || lp.topMargin != 0 || lp.rightMargin != 0 || lp.bottomMargin != 0
        ) {
            lp.width = width
            lp.height = height
            lp.gravity = gravity
            lp.setMargins(0, 0, 0, 0)
            overlay.layoutParams = lp
        }
        val wasRoom = bandHasRoom
        bandHasRoom = room
        if (room) {
            overlay.visibility = View.VISIBLE
            handler.removeCallbacks(hideOverlay)
        } else if (wasRoom) {
            overlay.visibility = View.GONE
            handler.removeCallbacks(hideOverlay)
        }
    }

    private fun rootToPreview(x: Float, y: Float): Pair<Float, Float> {
        val root = findViewById<View>(R.id.root)
        val stage = findViewById<View>(R.id.preview_stage)
        val scaler = findViewById<View>(R.id.preview_scaler)
        val rootLoc = IntArray(2)
        val stageLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        stage.getLocationOnScreen(stageLoc)
        val stageX = rootLoc[0] + x - stageLoc[0]
        val stageY = rootLoc[1] + y - stageLoc[1]
        val scaleX = scaler.scaleX.coerceAtLeast(0.01f)
        val scaleY = scaler.scaleY.coerceAtLeast(0.01f)
        val localX = (stageX - scaler.left - scaler.translationX - scaler.pivotX) / scaleX + scaler.pivotX
        val localY = (stageY - scaler.top - scaler.translationY - scaler.pivotY) / scaleY + scaler.pivotY
        return localX to localY
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshOutput()
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == defaultDisplayId() && presentation == null && failedDisplayId == null) return
            refreshOutput()
        }
        override fun onDisplayRemoved(displayId: Int) {
            if (failedDisplayId == displayId) failedDisplayId = null
            refreshOutput()
        }
    }

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteSelected(router: MediaRouter, type: Int, info: MediaRouter.RouteInfo) = noteRoute()
        override fun onRouteUnselected(router: MediaRouter, type: Int, info: MediaRouter.RouteInfo) = noteRoute()
        override fun onRouteAdded(router: MediaRouter, info: MediaRouter.RouteInfo) = Unit
        override fun onRouteRemoved(router: MediaRouter, info: MediaRouter.RouteInfo) = refreshOutput()
        override fun onRouteChanged(router: MediaRouter, info: MediaRouter.RouteInfo) = refreshOutput()
        override fun onRouteGrouped(router: MediaRouter, info: MediaRouter.RouteInfo, group: MediaRouter.RouteGroup, index: Int) = Unit
        override fun onRouteUngrouped(router: MediaRouter, info: MediaRouter.RouteInfo, group: MediaRouter.RouteGroup) = Unit
        override fun onRouteVolumeChanged(router: MediaRouter, info: MediaRouter.RouteInfo) = Unit
        override fun onRoutePresentationDisplayChanged(router: MediaRouter, info: MediaRouter.RouteInfo) = refreshOutput()
    }

    /** Route selection changed. A stop attempt re-reads here, not on every output refresh. */
    private fun noteRoute() {
        refreshOutput()
        if (castStopArmed) handler.post { settleCastStop() }
    }

    private val pump: Choreographer.FrameCallback = Choreographer.FrameCallback { frameTime ->
        if (!pumping) return@FrameCallback
        val shown = presentation
        if (shown == null) {
            pumping = false
            return@FrameCallback
        }
        if (frameTime - lastPumpNs < 33_000_000L) {
            Choreographer.getInstance().postFrameCallback(this.pump)
            return@FrameCallback
        }
        lastPumpNs = frameTime
        val preview = findViewById<PreviewView>(R.id.preview)
        val directView = findViewById<TextureView>(R.id.direct_preview)
        val copiesPhone = pictureCopiesPhone(SettingsStore(this).pictureChoice)
        shown.setPhoneCopy(copiesPhone)
        val streaming = copiesPhone ||
            preview?.previewStreamState?.value == PreviewView.StreamState.STREAMING ||
            directView?.visibility == View.VISIBLE
        val bitmap = try {
            if (copiesPhone) copyPhoneScreen()
            else if (directView?.visibility == View.VISIBLE) directView.bitmap
            else preview?.bitmap
        } catch (_: Exception) {
            null
        }
        val now = SystemClock.elapsedRealtime()
        if (bitmap != null) {
            nullSince = 0L
            framesCopied += 1
            shown.setFrame(bitmap)
            if (framesCopied == 1) publishOutput()
        } else if (resumed && streaming) {
            if (nullSince == 0L) nullSince = now
            if (now - nullSince > 3_000L) {
                failCopy()
                return@FrameCallback
            }
        } else {
            nullSince = 0L
        }
        if (pumping && presentation != null) Choreographer.getInstance().postFrameCallback(this.pump)
    }

    private var lastPumpNs = 0L
    private var nullSince = 0L

    private fun refreshOutput() {
        syncReceiverFromRoute()
        val display = chosenPresentationDisplay()
        val current = presentation
        if (display == null) {
            if (failedDisplayId != null && displayManager().getDisplay(failedDisplayId!!) == null) {
                failedDisplayId = null
            }
            if (current != null) closePresentation()
        } else if (current == null || current.display.displayId != display.displayId) {
            closePresentation()
            openPresentation(display)
        }
        publishOutput()
    }

    private fun openPresentation(display: Display) {
        if (failedDisplayId == display.displayId) return
        val shown = CameraPresentation(this, display)
        try {
            shown.show()
        } catch (_: Exception) {
            failedDisplayId = display.displayId
            try {
                shown.dismiss()
            } catch (_: Exception) {
            }
            return
        }
        presentation = shown
        framesCopied = 0
        nullSince = 0L
        startPump()
    }

    private fun closePresentation() {
        stopPump()
        val shown = presentation
        presentation = null
        framesCopied = 0
        if (shown != null) {
            try {
                shown.dismiss()
            } catch (_: Exception) {
            }
        }
    }

    private fun failCopy() {
        val id = presentation?.display?.displayId
        closePresentation()
        failedDisplayId = id
        publishOutput()
    }

    private fun startPump() {
        if (pumping) return
        pumping = true
        lastPumpNs = 0L
        Choreographer.getInstance().postFrameCallback(pump)
    }

    private fun stopPump() {
        pumping = false
        Choreographer.getInstance().removeFrameCallback(pump)
    }

    private fun publishOutput(remoteOnly: Boolean = false) {
        if (remoteOnly) {
            val remote = remoteLiveRoute()
            val airPlay = service?.airPlayShowing() == true
            val dlna = service?.dlnaShowing() == true
            if (facts.remoteLiveRoute != remote || facts.airPlayLive != airPlay || facts.dlnaLive != dlna) {
                facts = facts.copy(remoteLiveRoute = remote, airPlayLive = airPlay, dlnaLive = dlna)
            }
            return
        }
        val showing = presentation != null && framesCopied > 0
        val next = OutputFacts(
            presentationShowing = showing,
            wirelessRouteSelected = wirelessRouteSelected(),
            externalWithoutPresentation = externalWithoutPresentation(),
            presentationFailed = failedDisplayId != null && presentation == null,
            remoteLiveRoute = remoteLiveRoute(),
            airPlayLive = service?.airPlayShowing() == true,
            dlnaLive = service?.dlnaShowing() == true,
        )
        val mode = if (showing) presentation?.display?.let { modeOf(it) } else null
        val changed = next != facts || mode != presentationMode
        facts = next
        presentationMode = mode
        val storedCap = SettingsStore(this).capPreviewToDisplay
        service?.updatePreviewCap(previewCapSize(storedCap, facts.presentationShowing, presentationMode))
        applyOrangeDot()
        if (changed) {
            latest?.let { render(it) }
            findViewById<TextView>(R.id.output_text)?.text = outputLabel()
        }
        service?.noteHdmiOutput(
            presentation != null || selectedReceiver.kind == ReceiverKind.Display,
        )
        syncOutputLifetime()
        applyOrientation()
    }

    private fun outputLabel(): String {
        if ((facts.presentationShowing || facts.airPlayLive || facts.dlnaLive) && pictureCopiesPhone(SettingsStore(this).pictureChoice)) {
            return S("mirror")
        }
        return outputSentence(chooseOutput(facts))
    }

    private fun syncOutputLifetime() {
        val live = outputKeepsCamera(facts)
        val running = app().session()
        running?.noteOutput(live)
        if (app().isForeground()) return
        if (live && hasCamera() && !gateVisible()) {
            ensureSession()
            app().session()?.noteOutput(true)
        } else if (!live) {
            app().session()?.onAppBackground()
        }
    }

    private fun chosenPresentationDisplay(): Display? {
        when (selectedReceiver.kind) {
            ReceiverKind.Phone -> return null
            ReceiverKind.Route -> {
                val route = routeForChoice(selectedReceiver) ?: return null
                val routed = route.presentationDisplay
                return if (routed != null && routed.isValid) routed else null
            }
            ReceiverKind.Display -> {
                val id = selectedReceiver.id.toIntOrNull() ?: return null
                val display = displayManager().getDisplay(id) ?: return null
                return if (display.isValid) display else null
            }
            ReceiverKind.AirPlay -> return null
            ReceiverKind.Dlna -> return null
        }
    }

    private fun syncReceiverFromRoute() {
        val route = mediaRouter().getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO)
        val remote = route != null &&
            route.playbackType == MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE &&
            (route.supportedTypes and MediaRouter.ROUTE_TYPE_LIVE_VIDEO) != 0
        if (remote && route != null) {
            if (selectedReceiver.kind == ReceiverKind.AirPlay) {
                service?.stopAirPlay()
                stopAirPlayPump()
            }
            if (selectedReceiver.kind == ReceiverKind.Dlna) {
                service?.stopDlna()
                stopAirPlayPump()
            }
            selectedReceiver = ReceiverChoice(ReceiverKind.Route, routeKey(route))
            return
        }
        if (selectedReceiver.kind == ReceiverKind.Route) {
            selectedReceiver = phoneReceiver()
        }
        if (selectedReceiver.kind != ReceiverKind.AirPlay && service?.airPlayActive() == true) {
            restoreAirPlayChoice()
        }
        if (selectedReceiver.kind == ReceiverKind.AirPlay && service?.airPlayShowing() != true) {
            // Keep the choice while the session is starting or waiting for a PIN.
        }
        if (selectedReceiver.kind != ReceiverKind.Dlna &&
            selectedReceiver.kind != ReceiverKind.AirPlay &&
            service?.dlnaActive() == true
        ) {
            restoreDlnaChoice()
        }
        if (selectedReceiver.kind == ReceiverKind.Dlna && service?.dlnaShowing() != true) {
            // Keep the choice while the stream is starting.
        }
        if (selectedReceiver.kind == ReceiverKind.Display) {
            val id = selectedReceiver.id.toIntOrNull()
            val display = if (id == null) null else displayManager().getDisplay(id)
            if (display == null || !display.isValid) selectedReceiver = phoneReceiver()
        }
    }

    private fun routeKey(route: MediaRouter.RouteInfo): String {
        val name = route.getName(this)?.toString().orEmpty()
        val displayId = route.presentationDisplay?.displayId ?: -1
        return "$name#$displayId"
    }

    private fun routeForChoice(choice: ReceiverChoice): MediaRouter.RouteInfo? {
        val router = mediaRouter()
        for (i in 0 until router.routeCount) {
            val route = router.getRouteAt(i)
            if (routeKey(route) == choice.id) return route
        }
        return null
    }

    private fun wirelessRouteSelected(): Boolean {
        val route = mediaRouter().getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO) ?: return false
        if (route.playbackType != MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE) return false
        if ((route.supportedTypes and MediaRouter.ROUTE_TYPE_LIVE_VIDEO) == 0) return false
        return route.presentationDisplay == null
    }

    private fun remoteLiveRoute(): Boolean {
        val route = mediaRouter().getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO) ?: return false
        if (route.playbackType != MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE) return false
        return (route.supportedTypes and MediaRouter.ROUTE_TYPE_LIVE_VIDEO) != 0
    }

    private fun externalWithoutPresentation(): Boolean {
        val manager = displayManager()
        val defaultId = defaultDisplayId()
        val presentationIds = manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .map { it.displayId }
            .toSet()
        return manager.displays.any { display ->
            display.displayId != defaultId &&
                display.isValid &&
                (display.flags and Display.FLAG_PRIVATE) == 0 &&
                display.displayId !in presentationIds &&
                (display.flags and Display.FLAG_PRESENTATION) == 0
        }
    }

    private fun modeOf(display: Display): FrameSize? = try {
        val mode = display.mode
        val size = FrameSize(mode.physicalWidth, mode.physicalHeight)
        if (size.width <= 0 || size.height <= 0) null else size
    } catch (_: Exception) {
        null
    }

    private fun openReceiverPicker() {
        val routes = ArrayList<Pair<MediaRouter.RouteInfo, DetectedRoute>>()
        val router = mediaRouter()
        val defaultRoute = router.defaultRoute
        for (i in 0 until router.routeCount) {
            val route = router.getRouteAt(i)
            if (route == defaultRoute) continue
            if ((route.supportedTypes and MediaRouter.ROUTE_TYPE_LIVE_VIDEO) == 0) continue
            val name = route.getName(this)?.toString()?.trim().orEmpty()
            routes.add(
                route to DetectedRoute(
                    routeKey(route),
                    if (name.isEmpty()) S("Display") else name,
                    route.presentationDisplay?.displayId,
                ),
            )
        }
        val displays = ArrayList<DetectedDisplay>()
        val defaultId = defaultDisplayId()
        val presentationIds = displayManager()
            .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .map { it.displayId }
            .toSet()
        for (display in displayManager().displays) {
            if (display.displayId == defaultId || !display.isValid) continue
            if ((display.flags and Display.FLAG_PRIVATE) != 0) continue
            val presentation = display.displayId in presentationIds ||
                (display.flags and Display.FLAG_PRESENTATION) != 0
            val name = display.name?.trim().orEmpty()
            displays.add(
                DetectedDisplay(
                    display.displayId,
                    if (name.isEmpty()) S("Display") else name,
                    presentation,
                ),
            )
        }
        val airPlayAvailable = airPlaySenderAvailable(Build.VERSION.SDK_INT)
        val airplay = if (airPlayAvailable) {
            (airPlayFinder?.receivers ?: emptyList()).map {
                DetectedAirPlay(airPlayReceiverId(it), it.name.ifEmpty { S("AirPlay") })
            }
        } else {
            emptyList()
        }
        val dlna = (dlnaFinder?.renderers ?: emptyList()).map {
            DetectedDlna(it.id, it.name.ifEmpty { S("DLNA") }, it.controlUrl, it.host)
        }
        val listed = listedReceivers(
            routes.map { it.second },
            displays,
            airplay,
            airPlayAvailable,
            pictureCopiesPhone(SettingsStore(this).pictureChoice),
            dlna,
        )
        val labels = listed.map { item ->
            val name = if (item.choice.kind == ReceiverKind.Phone) S("This phone") else item.name
            if (item.copiesPhone) S("%1\$s. This copies the phone.", name) else name
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(S("Cast"))
            .setItems(labels.toTypedArray()) { _, which ->
                if (which !in listed.indices) return@setItems
                applyReceiverChoice(listed[which].choice, routes)
            }
            .show()
    }

    private fun applyReceiverChoice(
        next: ReceiverChoice,
        routes: List<Pair<MediaRouter.RouteInfo, DetectedRoute>>,
    ) {
        val previous = selectedReceiver
        selectedReceiver = chooseReceiver(selectedReceiver, next)
        val leavingAirPlay = next.kind != ReceiverKind.AirPlay &&
            (previous.kind == ReceiverKind.AirPlay || service?.airPlayActive() == true)
        if (leavingAirPlay) {
            pendingAirPlayId = null
            service?.stopAirPlay()
            stopAirPlayPump()
        }
        val previousDlna = previous.kind == ReceiverKind.Dlna || service?.dlnaActive() == true
        val switchingDlna = next.kind == ReceiverKind.Dlna && previousDlna && previous.id != next.id
        val leavingDlna = previousDlna && (next.kind != ReceiverKind.Dlna || switchingDlna)
        if (leavingDlna) {
            pendingDlnaId = null
            service?.stopDlna()
            stopAirPlayPump()
        }
        val router = mediaRouter()
        try {
            when (next.kind) {
                ReceiverKind.Phone, ReceiverKind.Display, ReceiverKind.AirPlay, ReceiverKind.Dlna -> {
                    router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO, router.defaultRoute)
                }
                ReceiverKind.Route -> {
                    val route = routes.firstOrNull { it.second.id == next.id }?.first
                        ?: routeForChoice(next)
                    if (route != null) {
                        router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO, route)
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (next.kind == ReceiverKind.AirPlay) startChosenAirPlay(next.id)
        if (next.kind == ReceiverKind.Dlna) startChosenDlna(next.id)
        refreshOutput()
    }

    private fun startAirPlayFinder() {
        if (!airPlaySenderAvailable(Build.VERSION.SDK_INT)) return
        if (airPlayFinder != null) return
        val finder = try {
            AirPlayFinder(this)
        } catch (_: Exception) {
            return
        }
        airPlayFinder = finder
        finder.start { }
        requestAirPlayScanPermission()
    }

    private fun requestAirPlayScanPermission() {
        if (!airPlayScanAskAllowed(
                sdk = Build.VERSION.SDK_INT,
                cameraGranted = hasCamera(),
                permissionRequestInFlight = cameraPermissionInFlight,
                scanPermissionMissing = !BleBeaconScanner.hasPermission(this),
                scanAskAnswered = airPlayScanAsked,
            )
        ) {
            return
        }
        airPlayScanAsked = true
        airPlayScanPermissionLauncher.launch(BleBeaconScanner.requiredPermissions())
    }

    private fun startChosenAirPlay(id: String) {
        if (!airPlaySenderAvailable(Build.VERSION.SDK_INT)) {
            Toast.makeText(this, S("AirPlay needs a newer Android."), Toast.LENGTH_LONG).show()
            selectedReceiver = phoneReceiver()
            return
        }
        val receiver = airPlayFinder?.find(id)
        if (receiver == null) {
            Toast.makeText(this, S("The receiver did not start."), Toast.LENGTH_LONG).show()
            selectedReceiver = phoneReceiver()
            return
        }
        ensureSession()
        pendingAirPlayId = id
        tryStartPendingAirPlay()
        startAirPlayPump()
    }

    private fun tryStartPendingAirPlay() {
        val id = pendingAirPlayId ?: return
        val bound = service ?: return
        val receiver = airPlayFinder?.find(id)
        if (receiver == null) {
            pendingAirPlayId = null
            Toast.makeText(this, S("The receiver did not start."), Toast.LENGTH_LONG).show()
            selectedReceiver = phoneReceiver()
            stopAirPlayPump()
            return
        }
        pendingAirPlayId = null
        val preview = findViewById<PreviewView>(R.id.preview)
        val width = preview?.width?.coerceAtLeast(2) ?: 1280
        val height = preview?.height?.coerceAtLeast(2) ?: 720
        bound.startAirPlay(receiver, width, height)
    }

    private val airPlayPump: Choreographer.FrameCallback = Choreographer.FrameCallback { frameTime ->
        if (!airPlayPumping) return@FrameCallback
        if (frameTime - lastAirPlayNs >= 33_000_000L) {
            lastAirPlayNs = frameTime
            val copiesPhone = pictureCopiesPhone(SettingsStore(this).pictureChoice)
            service?.noteAirPlayPhoneCopy(copiesPhone)
            if (copiesPhone) {
                val bitmap = try {
                    copyPhoneScreen()
                } catch (_: Exception) {
                    null
                }
                if (bitmap != null) {
                    service?.offerAirPlayFrame(bitmap)
                    service?.offerDlnaFrame(bitmap)
                }
            }
        }
        if (airPlayPumping) Choreographer.getInstance().postFrameCallback(this.airPlayPump)
    }

    private fun startAirPlayPump() {
        if (airPlayPumping) return
        airPlayPumping = true
        lastAirPlayNs = 0L
        Choreographer.getInstance().postFrameCallback(airPlayPump)
    }

    private fun stopAirPlayPump() {
        airPlayPumping = false
        service?.noteAirPlayPhoneCopy(false)
        Choreographer.getInstance().removeFrameCallback(airPlayPump)
    }

    private fun restoreAirPlayChoice() {
        val bound = service ?: return
        val id = bound.airPlayReceiverId()
        if (id.isEmpty() || !bound.airPlayActive()) return
        selectedReceiver = ReceiverChoice(ReceiverKind.AirPlay, id)
        startAirPlayPump()
    }

    private fun startDlnaFinder() {
        if (dlnaFinder != null) return
        val finder = try {
            DlnaFinder(this)
        } catch (_: Exception) {
            return
        }
        dlnaFinder = finder
        finder.start { }
    }

    private fun startChosenDlna(id: String) {
        val receiver = dlnaFinder?.find(id)
        if (receiver == null) {
            Toast.makeText(this, S("The TV could not play it."), Toast.LENGTH_LONG).show()
            selectedReceiver = phoneReceiver()
            return
        }
        ensureSession()
        pendingDlnaId = id
        tryStartPendingDlna()
        startAirPlayPump()
    }

    private fun tryStartPendingDlna() {
        val id = pendingDlnaId ?: return
        val bound = service ?: return
        val receiver = dlnaFinder?.find(id)
        if (receiver == null) {
            pendingDlnaId = null
            Toast.makeText(this, S("The TV could not play it."), Toast.LENGTH_LONG).show()
            selectedReceiver = phoneReceiver()
            stopAirPlayPump()
            return
        }
        pendingDlnaId = null
        val preview = findViewById<PreviewView>(R.id.preview)
        val width = preview?.width?.coerceAtLeast(2) ?: 1280
        val height = preview?.height?.coerceAtLeast(2) ?: 720
        bound.startDlna(receiver, width, height)
    }

    private fun restoreDlnaChoice() {
        val bound = service ?: return
        val id = bound.dlnaReceiverId()
        if (id.isEmpty() || !bound.dlnaActive()) return
        selectedReceiver = ReceiverChoice(ReceiverKind.Dlna, id)
        startAirPlayPump()
    }

    private fun askAirPlaySecret(name: String, pin: Boolean, answer: (String?) -> Unit) {
        if (isFinishing) {
            answer(null)
            return
        }
        val input = EditText(this)
        input.inputType = if (pin) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        input.hint = if (pin) S("PIN") else S("Password")
        MaterialAlertDialogBuilder(this)
            .setTitle(if (pin) S("Enter the PIN on the receiver.") else S("Enter the receiver password."))
            .setMessage(name)
            .setView(input)
            .setPositiveButton(S("Connect")) { _, _ -> answer(input.text?.toString()) }
            .setNegativeButton(S("Cancel")) { _, _ -> answer(null) }
            .setOnCancelListener { answer(null) }
            .show()
    }

    private fun copyPhoneScreen(): Bitmap? {
        val root = findViewById<View>(R.id.root) ?: return null
        if (root.width < 2 || root.height < 2) return null
        return try {
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            root.draw(canvas)
            val preview = findViewById<PreviewView>(R.id.preview)
            val directView = findViewById<TextureView>(R.id.direct_preview)
            val cameraView: View?
            val camera: Bitmap?
            if (directView?.visibility == View.VISIBLE) {
                cameraView = directView
                camera = directView.bitmap
            } else {
                cameraView = preview
                camera = preview?.bitmap
            }
            if (camera != null && cameraView != null && cameraView.width > 0 && cameraView.height > 0) {
                val dest = viewRectOnRoot(cameraView, root)
                canvas.drawBitmap(camera, null, dest, null)
                camera.recycle()
            }
            drawCopyChrome(canvas, root)
            bitmap
        } catch (_: Exception) {
            null
        }
    }

    private fun viewRectOnRoot(view: View, root: View): Rect {
        val rootLoc = IntArray(2)
        val viewLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        view.getLocationOnScreen(viewLoc)
        val left = viewLoc[0] - rootLoc[0]
        val top = viewLoc[1] - rootLoc[1]
        return Rect(left, top, left + view.width, top + view.height)
    }

    private fun drawCopyChrome(canvas: Canvas, root: View) {
        val ids = intArrayOf(
            R.id.blackout,
            R.id.hint_wider,
            R.id.hint_longer,
            R.id.overlay,
            R.id.orange_dot,
            R.id.sync_flash,
            R.id.camera_gate,
        )
        for (id in ids) {
            val view = findViewById<View>(id) ?: continue
            if (view.visibility != View.VISIBLE) continue
            val dest = viewRectOnRoot(view, root)
            canvas.save()
            canvas.translate(dest.left.toFloat(), dest.top.toFloat())
            view.draw(canvas)
            canvas.restore()
        }
    }

    private fun displayManager(): DisplayManager = getSystemService(DisplayManager::class.java)

    private fun mediaRouter(): MediaRouter = getSystemService(MEDIA_ROUTER_SERVICE) as MediaRouter

    @Suppress("DEPRECATION")
    private fun defaultDisplayId(): Int =
        if (Build.VERSION.SDK_INT >= 30) display?.displayId ?: 0
        else windowManager.defaultDisplay.displayId
}
