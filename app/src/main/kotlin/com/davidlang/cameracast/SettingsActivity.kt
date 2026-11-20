package com.davidlang.cameracast

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {
    private var service: SessionService? = null
    private var serviceBound = false
    private var ignoreSpinner = false
    private var ignoreSeconds = false
    private var ignoreFile = false
    private var ignoreSplit = false
    private var ignoreMbps = false
    private val orientationModes = listOf(
        ORI_LANDSCAPE,
        ORI_LANDSCAPE_LOCK,
        ORI_PORTRAIT,
        ORI_PORTRAIT_LOCK,
        ORI_ANY,
        ORI_ANY_LOCK,
        ORI_EXTERNAL,
    )
    private val bitrateModes = listOf("auto", "half", "double", "quad", "custom")
    private var rateModes = listOf("vbr", "cbr", "cq")
    private val audioRates = listOf(0, 64, 96, 128, 192, 256)
    private var codecs = listOf("h264")
    private var codecChoices = emptyList<EncoderChoice>()
    private var codecSpinner: Spinner? = null
    private var rateSpinner: Spinner? = null
    private val locationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        val ok = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        SettingsStore(this).gpsInVideo = ok
        val gps = findViewById<SwitchCompat>(R.id.gps)
        if (gps.isChecked != ok) gps.isChecked = ok
    }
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
            refreshRecordingChoices()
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
        wireRecordingSettings(store)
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
                service?.updateRecordingPreview()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun wireRecordingSettings(store: SettingsStore) {
        findViewById<TextView>(R.id.file_base_label).text = S("File name")
        val file = findViewById<EditText>(R.id.file_base)
        val example = findViewById<TextView>(R.id.file_example)
        ignoreFile = true
        file.setText(store.fileBase)
        ignoreFile = false
        showFileExample(example, store.fileBase)
        file.addTextChangedListener(simpleAfter {
            if (ignoreFile) return@simpleAfter
            val prefs = SettingsStore(this)
            prefs.fileBase = file.text?.toString() ?: ""
            val stored = prefs.fileBase
            showFileExample(example, stored)
            if (file.text?.toString() != stored && stored == DEFAULT_BASE && file.text.isNullOrBlank()) {
                ignoreFile = true
                file.setText(stored)
                file.setSelection(file.text.length)
                ignoreFile = false
            }
        })
        findViewById<TextView>(R.id.split_label).text = S("Split every N GB")
        val split = findViewById<EditText>(R.id.split_gb)
        ignoreSplit = true
        split.setText(if (store.splitGigabytes <= 0.0) "" else store.splitGigabytes.toString())
        ignoreSplit = false
        split.addTextChangedListener(simpleAfter {
            if (ignoreSplit) return@simpleAfter
            val raw = split.text?.toString()?.trim().orEmpty()
            val value = if (raw.isEmpty()) 0.0 else raw.toDoubleOrNull() ?: return@simpleAfter
            SettingsStore(this).splitGigabytes = value
        })
        findViewById<TextView>(R.id.codec_label).text = S("Video codec")
        codecSpinner = findViewById(R.id.codec)
        val codecNote = findViewById<TextView>(R.id.codec_note)
        codecNote.text = S("HEVC and AV1 are harder for some editors to open.")
        codecSpinner?.onItemSelectedListener = selected { position ->
            if (ignoreSpinner) return@selected
            if (position !in codecs.indices) return@selected
            SettingsStore(this).videoCodec = codecs[position]
            refreshRateChoices(SettingsStore(this))
            showEncoderInfo()
        }
        refreshRecordingChoices()
        findViewById<TextView>(R.id.bitrate_label).text = S("Video bitrate")
        val bitrateLabels = listOf(S("Auto"), S("Half"), S("Double"), S("Quad"), S("Custom Mbps"))
        val bitrate = findViewById<Spinner>(R.id.bitrate)
        bitrate.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, bitrateLabels)
        val custom = findViewById<EditText>(R.id.custom_mbps)
        ignoreMbps = true
        custom.setText(store.videoBitrateMbps.toString())
        ignoreMbps = false
        val modeIndex = bitrateModes.indexOf(store.videoBitrateMode).let { if (it < 0) 0 else it }
        ignoreSpinner = true
        bitrate.setSelection(modeIndex)
        ignoreSpinner = false
        custom.visibility = if (store.videoBitrateMode == "custom") View.VISIBLE else View.GONE
        bitrate.onItemSelectedListener = selected { position ->
            if (ignoreSpinner) return@selected
            val mode = bitrateModes[position]
            SettingsStore(this).videoBitrateMode = mode
            custom.visibility = if (mode == "custom") View.VISIBLE else View.GONE
            showEncoderInfo()
        }
        custom.addTextChangedListener(simpleAfter {
            if (ignoreMbps) return@simpleAfter
            val value = custom.text?.toString()?.toDoubleOrNull() ?: return@simpleAfter
            SettingsStore(this).videoBitrateMbps = value
            showEncoderInfo()
        })
        findViewById<TextView>(R.id.rate_label).text = S("Rate control")
        rateSpinner = findViewById(R.id.rate)
        findViewById<TextView>(R.id.cbr_note).text = S("Constant bitrate may split a pause into the next part.")
        rateSpinner?.onItemSelectedListener = selected { position ->
            if (ignoreSpinner) return@selected
            if (position !in rateModes.indices) return@selected
            val mode = rateModes[position]
            SettingsStore(this).rateControl = mode
            findViewById<TextView>(R.id.cbr_note).visibility = if (mode == "cbr") View.VISIBLE else View.GONE
            showEncoderInfo()
        }
        refreshRateChoices(store)
        findViewById<TextView>(R.id.audio_bitrate_label).text = S("Audio bitrate")
        val audioLabels = audioRates.map { if (it == 0) S("Auto") else S("%1\$d kbps", it) }
        val audioSpinner = findViewById<Spinner>(R.id.audio_bitrate)
        audioSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, audioLabels)
        val audioIndex = audioRates.indexOf(store.audioBitrateKbps).let { if (it < 0) 0 else it }
        ignoreSpinner = true
        audioSpinner.setSelection(audioIndex)
        ignoreSpinner = false
        audioSpinner.onItemSelectedListener = selected { position ->
            if (ignoreSpinner) return@selected
            SettingsStore(this).audioBitrateKbps = audioRates[position]
            showEncoderInfo()
        }
        val gps = findViewById<SwitchCompat>(R.id.gps)
        gps.text = S("Location in video")
        gps.isChecked = store.gpsInVideo
        findViewById<TextView>(R.id.gps_note).text =
            S("The location is stored in the movie and travels with the file when you share it.")
        gps.setOnCheckedChangeListener { _, checked ->
            if (!checked) {
                SettingsStore(this).gpsInVideo = false
                return@setOnCheckedChangeListener
            }
            if (hasLocation()) {
                SettingsStore(this).gpsInVideo = true
                return@setOnCheckedChangeListener
            }
            locationLauncher.launch(arrayOf(
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ))
        }
        findViewById<TextView>(R.id.orientation_label).text = S("Orientation")
        val orientationLabels = listOf(
            S("Landscape (either way)"),
            S("Landscape (locked while live)"),
            S("Portrait (either way)"),
            S("Portrait (locked while live)"),
            S("Any (follow sensor)"),
            S("Any (locked while live)"),
            S("Match the external display"),
        )
        val orientation = findViewById<Spinner>(R.id.orientation)
        orientation.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, orientationLabels)
        val orientationIndex = orientationModes.indexOf(store.orientationMode).let { if (it < 0) 0 else it }
        ignoreSpinner = true
        orientation.setSelection(orientationIndex)
        ignoreSpinner = false
        orientation.onItemSelectedListener = selected { position ->
            if (ignoreSpinner) return@selected
            SettingsStore(this).orientationMode = orientationModes[position]
        }
        showEncoderInfo()
    }

    private fun offeredNow(): List<EncoderChoice> {
        val all = listHardwareEncoders()
        val target = service?.recordingChoice() ?: return all
        return codecsForCamera(all, target.first.width, target.first.height, target.second) { choice, width, height, fps ->
            encoderSupportsFrame(choice.name, choice.mime, width, height, fps)
        }
    }

    private fun refreshRecordingChoices() {
        codecChoices = offeredNow()
        codecs = codecChoices.map { it.codec }.ifEmpty { listOf("h264") }
        val spinner = codecSpinner ?: return
        val labels = codecs.map { codecLabel(it) }
        val prefs = SettingsStore(this)
        val pick = codecOrDefault(prefs.videoCodec, codecChoices)
        if (pick != prefs.videoCodec) prefs.videoCodec = pick
        ignoreSpinner = true
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val index = codecs.indexOf(pick).let { if (it < 0) 0 else it }
        spinner.setSelection(index)
        refreshRateChoices(prefs)
        ignoreSpinner = false
        showEncoderInfo()
    }

    private fun refreshRateChoices(prefs: SettingsStore) {
        val spinner = rateSpinner ?: return
        val codec = codecOrDefault(prefs.videoCodec, codecChoices)
        val choice = codecChoices.firstOrNull { it.codec == codec }
        val supported = if (choice == null) setOf("vbr") else supportedRateModes(choice.name, choice.mime)
        rateModes = rateModesOffered(supported)
        val labels = rateModes.map { rateLabel(it) }
        val pick = if (prefs.rateControl in rateModes) prefs.rateControl else rateModes.first()
        if (pick != prefs.rateControl) prefs.rateControl = pick
        ignoreSpinner = true
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spinner.setSelection(rateModes.indexOf(pick).coerceAtLeast(0))
        ignoreSpinner = false
        findViewById<TextView>(R.id.cbr_note).visibility = if (pick == "cbr") View.VISIBLE else View.GONE
    }

    private fun rateLabel(mode: String): String = when (mode) {
        "cbr" -> S("Constant bitrate")
        "cq" -> S("Constant quality")
        else -> S("Variable bitrate")
    }

    private fun showFileExample(view: TextView, base: String) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        view.text = partFileName(base, stamp, 1)
    }

    private fun showEncoderInfo() {
        val prefs = SettingsStore(this)
        val codec = codecOrDefault(prefs.videoCodec, codecChoices)
        val choice = codecChoices.firstOrNull { it.codec == codec }
        val name = choice?.name ?: codecLabel(codec)
        val mime = videoMime(codec)
        val range = if (choice != null) bitrateRange(choice.name, mime) else 500_000 to 80_000_000
        val target = service?.recordingChoice()
        val auto = if (target != null) {
            autoVideoBitrate(target.first.width, target.first.height, target.second)
        } else {
            autoVideoBitrate(1920, 1080, 30)
        }
        val bps = chooseVideoBitrate(auto, prefs.videoBitrateMode, prefs.videoBitrateMbps, range.first, range.second)
        val audio = chooseAudioBitrate(prefs.audioBitrateKbps)
        val mb = megabytesPerMinute(bps, audio)
        val splits = choice != null && choice.name in prefs.paddingEncoders()
        val info = findViewById<TextView>(R.id.encoder_info)
        info.text = if (splits) {
            S(
                "Encoder %1\$s, %2\$d to %3\$d bps, Auto %4\$d bps, %5\$.1f MB per minute. Pauses start the next part.",
                name,
                range.first,
                range.second,
                auto,
                mb,
            )
        } else {
            S(
                "Encoder %1\$s, %2\$d to %3\$d bps, Auto %4\$d bps, %5\$.1f MB per minute. Pauses stay in the file.",
                name,
                range.first,
                range.second,
                auto,
                mb,
            )
        }
    }

    private fun hasLocation(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }

    private fun simpleAfter(block: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = block()
    }

    private fun selected(block: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = block(position)
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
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
