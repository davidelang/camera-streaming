package com.davidlang.cameracast

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.WindowCompat

class SettingsActivity : AppCompatActivity() {
    private var service: SessionService? = null
    private var serviceBound = false
    private var ignoreSpinner = false
    private var ignoreSeconds = false
    private val caps = listOf(
        null,
        FrameSize(3840, 2160),
        FrameSize(2560, 1440),
        FrameSize(1920, 1080),
        FrameSize(1280, 720),
        FrameSize(720, 480),
    )

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? SessionService.LocalBinder)?.service()
            findViewById<SwitchCompat>(R.id.front).isEnabled = service?.writingFrames() != true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        padForSystemBars(findViewById(R.id.screen))
        val store = SettingsStore(this)
        findViewById<Button>(R.id.close).apply {
            text = S("Close")
            setOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.quality_label).text = S("Recording size")
        val landscape = findViewById<SwitchCompat>(R.id.landscape)
        landscape.text = S("Lock landscape")
        landscape.isChecked = store.landscapeLock
        landscape.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).landscapeLock = checked
        }
        val audio = findViewById<SwitchCompat>(R.id.audio)
        audio.text = S("Record audio")
        audio.isChecked = store.recordAudio
        audio.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).recordAudio = checked
        }
        val bump = findViewById<SwitchCompat>(R.id.volume_bump)
        bump.text = S("Raise the volume for the sync mark")
        bump.isChecked = store.volumeBump
        bump.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).volumeBump = checked
        }
        val blank = findViewById<SwitchCompat>(R.id.blank)
        blank.text = S("Blank the picture while paused")
        blank.isChecked = store.blankPreviewOnPause
        blank.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).blankPreviewOnPause = checked
        }
        val previewCap = findViewById<SwitchCompat>(R.id.preview_cap)
        previewCap.text = S("Match the preview to the TV")
        previewCap.isChecked = store.capPreviewToDisplay
        previewCap.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).capPreviewToDisplay = checked
        }
        val fourByThree = findViewById<SwitchCompat>(R.id.preview_four_by_three)
        fourByThree.text = S("4:3 preview")
        fourByThree.isChecked = store.previewFourByThree
        fourByThree.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).previewFourByThree = checked
            service?.updatePreviewAspect()
        }
        val fullScreen = findViewById<SwitchCompat>(R.id.full_screen)
        fullScreen.text = S("Full screen")
        fullScreen.isChecked = store.fullScreen
        fullScreen.setOnCheckedChangeListener { _, checked ->
            val prefs = SettingsStore(this)
            prefs.fullScreen = checked
            val stored = prefs.fullScreen
            if (fullScreen.isChecked != stored) fullScreen.isChecked = stored
        }
        val hide = findViewById<SwitchCompat>(R.id.overlay_hide)
        hide.text = S("Hide the controls")
        hide.isChecked = store.overlayAutoHide
        hide.setOnCheckedChangeListener { _, checked ->
            val prefs = SettingsStore(this)
            prefs.overlayAutoHide = checked
            val stored = prefs.overlayAutoHide
            if (hide.isChecked != stored) hide.isChecked = stored
        }
        findViewById<TextView>(R.id.overlay_seconds_label).text = S("Seconds before the controls hide")
        val seconds = findViewById<EditText>(R.id.overlay_seconds)
        ignoreSeconds = true
        seconds.setText(store.overlaySeconds.toString())
        ignoreSeconds = false
        seconds.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (ignoreSeconds) return
                val value = s?.toString()?.toIntOrNull() ?: return
                if (value < 1) return
                val prefs = SettingsStore(this@SettingsActivity)
                prefs.overlaySeconds = value
                val stored = prefs.overlaySeconds.toString()
                if (stored != s.toString()) {
                    ignoreSeconds = true
                    seconds.setText(stored)
                    seconds.setSelection(seconds.text.length)
                    ignoreSeconds = false
                }
            }
        })
        val front = findViewById<SwitchCompat>(R.id.front)
        front.text = S("Use the front camera")
        front.isChecked = store.preferFront
        front.setOnCheckedChangeListener { _, checked ->
            if (service?.writingFrames() == true) {
                front.isChecked = SettingsStore(this).preferFront
                return@setOnCheckedChangeListener
            }
            val intrinsic = SettingsStore(this).rearIntrinsic
            service?.selectLens(checked, intrinsic, breakSpan = false)
            if (service == null) {
                val prefs = SettingsStore(this)
                prefs.preferFront = checked
            }
        }
        val labels = caps.map { size ->
            if (size == null) S("Highest") else S("%1\$d by %2\$d", size.width, size.height)
        }
        val spinner = findViewById<Spinner>(R.id.quality)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val current = store.qualityCap
        val index = caps.indexOfFirst { it == current }.let { if (it < 0) 0 else it }
        ignoreSpinner = true
        spinner.setSelection(index)
        ignoreSpinner = false
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ignoreSpinner) return
                SettingsStore(this@SettingsActivity).qualityCap = caps[position]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    override fun onStart() {
        super.onStart()
        serviceBound = bindService(Intent(this, SessionService::class.java), connection, 0)
    }

    override fun onStop() {
        if (serviceBound) {
            unbindService(connection)
            serviceBound = false
        }
        service = null
        super.onStop()
    }
}
