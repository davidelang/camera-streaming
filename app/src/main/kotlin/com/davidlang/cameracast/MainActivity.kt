package com.davidlang.cameracast

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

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
    private var trackingZoom = false
    private var lensSignature = ""
    private var lastToast: String? = null

    private val manualLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        requestNeededPermissions()
    }
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { onPermissions() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val bound = (binder as? SessionService.LocalBinder)?.service() ?: return
            service = bound
            bound.listener = { snapshot -> runOnUiThread { render(snapshot) } }
            bound.syncFlash = { durationMs -> runOnUiThread { showSyncFlash(durationMs) } }
            attachPreview()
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
        val preview = findViewById<PreviewView>(R.id.preview)
        preview.scaleType = PreviewView.ScaleType.FILL_CENTER
        preview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        wireControls()
        findViewById<View>(R.id.root).setOnTouchListener { _, event -> onRootTouch(event) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val phase = service?.snapshot()?.phase
                if (phase == Phase.Recording || phase == Phase.Paused || phase == Phase.Finalizing) {
                    moveTaskToBack(true)
                } else {
                    finish()
                }
            }
        })
        applyOrientation()
        hideBars()
        if (!store.manualSeen) {
            manualLauncher.launch(Intent(this, ManualActivity::class.java))
        } else {
            requestNeededPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        if (hasCamera()) {
            SessionService.start(this)
            bindService(Intent(this, SessionService::class.java), connection, BIND_AUTO_CREATE)
        }
    }

    override fun onResume() {
        super.onResume()
        applyOrientation()
        hideBars()
        service?.updateRotation(displayRotation())
        latest?.let { render(it) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    override fun onStop() {
        if (service != null) {
            service?.listener = null
            service?.syncFlash = null
            unbindService(connection)
            service = null
        }
        handler.removeCallbacks(hideFlash)
        findViewById<View>(R.id.sync_flash)?.visibility = View.GONE
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) {
            val phase = latest?.phase
            if (phase != Phase.Recording && phase != Phase.Paused && phase != Phase.Finalizing) {
                stopService(Intent(this, SessionService::class.java))
            }
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        service?.updateRotation(displayRotation())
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
        findViewById<Button>(R.id.start).text = S("Start")
        findViewById<Button>(R.id.stop).text = S("Stop")
        findViewById<Button>(R.id.help).text = S("Help")
        findViewById<Button>(R.id.settings).text = S("Settings")
        findViewById<Button>(R.id.about).text = S("About")
        findViewById<TextView>(R.id.help_text).text = listOf(
            S("Tap once to focus. Tap twice to show or hide this panel."),
            S("Start and Stop are separate. Volume Up double-press starts, pauses, or resumes. Volume Up long-press stops and does not start a recording."),
            S("Pinch or the volume keys to zoom. A circle at the edge means another lens. Three fingers double-tap, or a lens control, switches lens."),
            S("Open Settings, About, or Help for the manual."),
        ).joinToString("\n")
        findViewById<Button>(R.id.start).setOnClickListener {
            service?.startRecording()
            bumpOverlay()
        }
        findViewById<Button>(R.id.stop).setOnClickListener {
            service?.stopRecording()
            bumpOverlay()
        }
        findViewById<Button>(R.id.help).setOnClickListener {
            startActivity(Intent(this, ManualActivity::class.java))
        }
        findViewById<Button>(R.id.about).setOnClickListener {
            startActivity(Intent(this, ManualActivity::class.java).putExtra(ManualActivity.EXTRA_ABOUT, true))
        }
        findViewById<Button>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<TextView>(R.id.blocked).setOnClickListener { requestNeededPermissions() }
        findViewById<SeekBar>(R.id.zoom).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) service?.setLinearZoom(progress / 1000f)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                trackingZoom = true
                handler.removeCallbacks(hideOverlay)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                trackingZoom = false
                scheduleHide()
            }
        })
    }

    private fun requestNeededPermissions() {
        val missing = neededPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) onPermissions() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun onPermissions() {
        val blocked = findViewById<TextView>(R.id.blocked)
        if (!hasCamera()) {
            blocked.visibility = View.VISIBLE
            blocked.text = S("Camera Cast needs the camera to show the preview. Tap to grant camera access.")
            return
        }
        blocked.visibility = View.GONE
        SessionService.start(this)
        if (service == null) {
            bindService(Intent(this, SessionService::class.java), connection, BIND_AUTO_CREATE)
        } else {
            attachPreview()
        }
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
        state.text = when (snapshot.phase) {
            Phase.Recording -> S("Recording.")
            Phase.Paused -> S("Recording is paused.")
            Phase.Finalizing -> S("Saving the recording.")
            else -> S("Preview.")
        }
        findViewById<Button>(R.id.start).isEnabled = snapshot.phase == Phase.Preview
        findViewById<Button>(R.id.stop).isEnabled =
            snapshot.phase == Phase.Recording || snapshot.phase == Phase.Paused
        val blackout = findViewById<View>(R.id.blackout)
        val blank = snapshot.phase == Phase.Paused && SettingsStore(this).blankPreviewOnPause
        blackout.visibility = if (blank) View.VISIBLE else View.GONE
        if (snapshot.phase == Phase.Idle) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (!trackingZoom) {
            findViewById<SeekBar>(R.id.zoom).progress = (snapshot.linearZoom * 1000f).toInt().coerceIn(0, 1000)
        }
        val signature = snapshot.lenses.joinToString { "${it.front}:${it.intrinsic}:${it.label}" }
        if (signature != lensSignature) {
            lensSignature = signature
            val row = findViewById<LinearLayout>(R.id.lenses)
            row.removeAllViews()
            for (choice in snapshot.lenses) {
                val button = Button(this)
                button.text = choice.label
                button.setOnClickListener {
                    service?.selectLens(choice.front, choice.intrinsic, breakSpan = true)
                    bumpOverlay()
                }
                row.addView(button)
            }
        }
        val note = snapshot.message
        if (note != null && note != lastToast) {
            lastToast = note
            Toast.makeText(this, note, Toast.LENGTH_LONG).show()
        }
        showHint(snapshot)
    }

    private fun showHint(snapshot: SessionSnapshot) {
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
                val preview = findViewById<PreviewView>(R.id.preview)
                service?.focusAt(event.x, event.y, preview.meteringPointFactory)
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
                service?.stepZoom(1)
                latest?.let { showHint(it) }
            }
            VolumeAction.ZoomOut -> {
                pinchIn = false
                service?.stepZoom(-1)
                latest?.let { showHint(it) }
            }
            VolumeAction.ToggleOverlay -> toggleOverlay()
            VolumeAction.StartOrPauseResume -> when (service?.snapshot()?.phase) {
                Phase.Preview -> service?.startRecording()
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

    private fun toggleOverlay() {
        val overlay = findViewById<View>(R.id.overlay)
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
        if (!trackingZoom) handler.postDelayed(hideOverlay, 4_500)
    }

    private val hideOverlay = Runnable {
        if (!trackingZoom) findViewById<View>(R.id.overlay).visibility = View.GONE
    }

    private fun applyOrientation() {
        requestedOrientation = if (SettingsStore(this).landscapeLock) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    private fun hideBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun hasCamera(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun neededPermissions(): List<String> {
        val list = ArrayList<String>()
        list.add(Manifest.permission.CAMERA)
        list.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= 28) list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        return list
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int =
        if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_0
        else windowManager.defaultDisplay.rotation

    private fun touchInside(view: View, event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        return x >= view.left && x <= view.right && y >= view.top && y <= view.bottom
    }
}
