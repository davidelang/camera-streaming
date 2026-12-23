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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {
    private var service: SessionService? = null
    private var serviceBound = false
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
    private var codecDropdown: MaterialAutoCompleteTextView? = null
    private var rateDropdown: MaterialAutoCompleteTextView? = null
    private val locationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        val ok = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        SettingsStore(this).gpsInVideo = ok
        val gps = findViewById<MaterialSwitch>(R.id.gps)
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
            applyFrontEnabled()
            refreshRecordingChoices()
            wireMicrophones(SettingsStore(this@SettingsActivity))
            service?.refreshHdmiMicrophone()
            service?.refreshAirPlayAudio()
            service?.refreshDlnaAudio()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_settings)
        padForSystemBars(findViewById(R.id.app_bar), findViewById(R.id.content))
        val store = SettingsStore(this)
        findViewById<MaterialToolbar>(R.id.close).apply {
            title = S("Settings")
            navigationContentDescription = S("Close")
            setNavigationOnClickListener { finish() }
        }
        findViewById<MaterialButton>(R.id.chromecast_setup).apply {
            text = S("Set up a Chromecast")
            setOnClickListener { startActivity(Intent(this@SettingsActivity, CastSetupActivity::class.java)) }
        }
        findViewById<TextInputLayout>(R.id.quality_layout).hint = S("Recording size")
        wireRecordingSettings(store)
        val audio = findViewById<MaterialSwitch>(R.id.audio)
        audio.text = S("Record audio")
        audio.isChecked = store.recordAudio
        audio.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).recordAudio = checked
            service?.refreshHdmiMicrophone()
            service?.refreshAirPlayAudio()
            service?.refreshDlnaAudio()
        }
        wireMicrophones(store)
        val bump = findViewById<MaterialSwitch>(R.id.volume_bump)
        bump.text = S("Raise the volume for the sync mark")
        bump.isChecked = store.volumeBump
        bump.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).volumeBump = checked
        }
        val blank = findViewById<MaterialSwitch>(R.id.blank)
        blank.text = S("Blank the picture while paused")
        blank.isChecked = store.blankPreviewOnPause
        blank.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).blankPreviewOnPause = checked
        }
        val previewCap = findViewById<MaterialSwitch>(R.id.preview_cap)
        previewCap.text = S("Match the preview to the TV")
        previewCap.isChecked = store.capPreviewToDisplay
        previewCap.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).capPreviewToDisplay = checked
        }
        findViewById<TextInputLayout>(R.id.picture_layout).hint = S("Picture on the other screen")
        val pictureChoices = listOf(PICTURE_CAMERA, PICTURE_PHONE)
        val pictureLabels = listOf(S("Camera picture"), S("Copy of this phone"))
        val picture = findViewById<MaterialAutoCompleteTextView>(R.id.picture)
        val pictureIndex = pictureChoices.indexOf(store.pictureChoice).let { if (it < 0) 0 else it }
        setDropdownChoices(picture, pictureLabels, pictureIndex)
        picture.setOnItemClickListener { _, _, position, _ ->
            if (position !in pictureChoices.indices) return@setOnItemClickListener
            SettingsStore(this).pictureChoice = pictureChoices[position]
            service?.refreshAirPlayAudio()
            service?.refreshDlnaAudio()
        }
        val fullScreen = findViewById<MaterialSwitch>(R.id.full_screen)
        fullScreen.text = S("Full screen")
        fullScreen.isChecked = store.fullScreen
        fullScreen.setOnCheckedChangeListener { _, checked ->
            val prefs = SettingsStore(this)
            prefs.fullScreen = checked
            val stored = prefs.fullScreen
            if (fullScreen.isChecked != stored) fullScreen.isChecked = stored
        }
        val hide = findViewById<MaterialSwitch>(R.id.overlay_hide)
        hide.text = S("Hide the controls")
        hide.isChecked = store.overlayAutoHide
        hide.setOnCheckedChangeListener { _, checked ->
            val prefs = SettingsStore(this)
            prefs.overlayAutoHide = checked
            val stored = prefs.overlayAutoHide
            if (hide.isChecked != stored) hide.isChecked = stored
        }
        findViewById<TextInputLayout>(R.id.overlay_seconds_layout).hint = S("Seconds before the controls hide")
        val seconds = findViewById<TextInputEditText>(R.id.overlay_seconds)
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
                    seconds.setSelection(seconds.text?.length ?: 0)
                    ignoreSeconds = false
                }
            }
        })
        val front = findViewById<MaterialSwitch>(R.id.front)
        front.text = S("Use the front camera")
        front.isChecked = store.preferFront
        wireAdvancedCameras(store, front)
        val labels = caps.map { size ->
            if (size == null) S("Highest") else S("%1\$d by %2\$d", size.width, size.height)
        }
        val quality = findViewById<MaterialAutoCompleteTextView>(R.id.quality)
        val current = store.qualityCap
        val index = caps.indexOfFirst { it == current }.let { if (it < 0) 0 else it }
        setDropdownChoices(quality, labels, index)
        quality.setOnItemClickListener { _, _, position, _ ->
            if (position !in caps.indices) return@setOnItemClickListener
            SettingsStore(this@SettingsActivity).qualityCap = caps[position]
            service?.updateRecordingPreview()
        }
    }

    private fun wireMicrophones(store: SettingsStore) {
        val choices = service?.microphoneChoices() ?: micChoices(inputMics(this), false, S("USB camera"))
        val ids = ArrayList<String>()
        val labels = ArrayList<String>()
        ids.add(MIC_DEFAULT)
        labels.add(S("Default"))
        for (choice in choices) {
            if (choice.id in ids) continue
            ids.add(choice.id)
            labels.add(choice.label)
        }
        val stored = store.movieMic
        if (stored.isNotEmpty() && stored !in ids) {
            ids.add(stored)
            labels.add(if (stored == MIC_USB) S("USB camera") else stored)
        }
        findViewById<TextInputLayout>(R.id.movie_mic_layout).hint = S("Microphone")
        val dropdown = findViewById<MaterialAutoCompleteTextView>(R.id.movie_mic)
        val index = ids.indexOf(stored).let { if (it < 0) 0 else it }
        setDropdownChoices(dropdown, labels, index)
        dropdown.setOnItemClickListener { _, _, position, _ ->
            if (position !in ids.indices) return@setOnItemClickListener
            SettingsStore(this).movieMic = ids[position]
            service?.refreshHdmiMicrophone()
            service?.refreshAirPlayAudio()
            service?.refreshDlnaAudio()
        }
        val multi = findViewById<MaterialSwitch>(R.id.multi_mic)
        multi.text = S("Record other microphones")
        multi.isChecked = store.multiMic
        findViewById<TextView>(R.id.multi_mic_note).text =
            S("Each other microphone is saved as its own file, named with the take. They are not in the movie.")
        val extras = findViewById<LinearLayout>(R.id.extra_mics)
        fun showExtras(on: Boolean) {
            extras.visibility = if (on) View.VISIBLE else View.GONE
            if (!on) return
            extras.removeAllViews()
            val selected = SettingsStore(this).extraMicIds()
            for (choice in choices) {
                val row = MaterialSwitch(this)
                row.text = choice.label
                row.isChecked = choice.id in selected
                row.setOnCheckedChangeListener { _, checked ->
                    val prefs = SettingsStore(this)
                    val next = HashSet(prefs.extraMicIds())
                    if (checked) next.add(choice.id) else next.remove(choice.id)
                    prefs.putExtraMicIds(next)
                }
                extras.addView(row)
            }
        }
        showExtras(store.multiMic)
        multi.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).multiMic = checked
            showExtras(checked)
        }
    }

    private fun wireRecordingSettings(store: SettingsStore) {
        findViewById<TextInputLayout>(R.id.file_base_layout).hint = S("File name")
        val file = findViewById<TextInputEditText>(R.id.file_base)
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
                file.setSelection(file.text?.length ?: 0)
                ignoreFile = false
            }
        })
        findViewById<TextInputLayout>(R.id.split_gb_layout).hint = S("Split every N GB")
        val split = findViewById<TextInputEditText>(R.id.split_gb)
        ignoreSplit = true
        split.setText(if (store.splitGigabytes <= 0.0) "" else store.splitGigabytes.toString())
        ignoreSplit = false
        split.addTextChangedListener(simpleAfter {
            if (ignoreSplit) return@simpleAfter
            val raw = split.text?.toString()?.trim().orEmpty()
            val value = if (raw.isEmpty()) 0.0 else raw.toDoubleOrNull() ?: return@simpleAfter
            SettingsStore(this).splitGigabytes = value
        })
        findViewById<TextInputLayout>(R.id.codec_layout).hint = S("Video codec")
        codecDropdown = findViewById(R.id.codec)
        val codecNote = findViewById<TextView>(R.id.codec_note)
        codecNote.text = S("HEVC and AV1 are harder for some editors to open.")
        codecDropdown?.setOnItemClickListener { _, _, position, _ ->
            if (position !in codecs.indices) return@setOnItemClickListener
            SettingsStore(this).videoCodec = codecs[position]
            refreshRateChoices(SettingsStore(this))
            showEncoderInfo()
        }
        refreshRecordingChoices()
        findViewById<TextInputLayout>(R.id.bitrate_layout).hint = S("Video bitrate")
        val bitrateLabels = listOf(S("Auto"), S("Half"), S("Double"), S("Quad"), S("Custom Mbps"))
        val bitrate = findViewById<MaterialAutoCompleteTextView>(R.id.bitrate)
        val customLayout = findViewById<TextInputLayout>(R.id.custom_mbps_layout)
        customLayout.hint = S("Custom Mbps")
        val custom = findViewById<TextInputEditText>(R.id.custom_mbps)
        ignoreMbps = true
        custom.setText(store.videoBitrateMbps.toString())
        ignoreMbps = false
        val modeIndex = bitrateModes.indexOf(store.videoBitrateMode).let { if (it < 0) 0 else it }
        setDropdownChoices(bitrate, bitrateLabels, modeIndex)
        customLayout.visibility = if (store.videoBitrateMode == "custom") View.VISIBLE else View.GONE
        bitrate.setOnItemClickListener { _, _, position, _ ->
            if (position !in bitrateModes.indices) return@setOnItemClickListener
            val mode = bitrateModes[position]
            SettingsStore(this).videoBitrateMode = mode
            customLayout.visibility = if (mode == "custom") View.VISIBLE else View.GONE
            showEncoderInfo()
        }
        custom.addTextChangedListener(simpleAfter {
            if (ignoreMbps) return@simpleAfter
            val value = custom.text?.toString()?.toDoubleOrNull() ?: return@simpleAfter
            SettingsStore(this).videoBitrateMbps = value
            showEncoderInfo()
        })
        findViewById<TextInputLayout>(R.id.rate_layout).hint = S("Rate control")
        rateDropdown = findViewById(R.id.rate)
        findViewById<TextView>(R.id.cbr_note).text = S("Constant bitrate may split a pause into the next part.")
        rateDropdown?.setOnItemClickListener { _, _, position, _ ->
            if (position !in rateModes.indices) return@setOnItemClickListener
            val mode = rateModes[position]
            SettingsStore(this).rateControl = mode
            findViewById<TextView>(R.id.cbr_note).visibility = if (mode == "cbr") View.VISIBLE else View.GONE
            showEncoderInfo()
        }
        refreshRateChoices(store)
        findViewById<TextInputLayout>(R.id.audio_bitrate_layout).hint = S("Audio bitrate")
        val audioLabels = audioRates.map { if (it == 0) S("Auto") else S("%1\$d kbps", it) }
        val audioDropdown = findViewById<MaterialAutoCompleteTextView>(R.id.audio_bitrate)
        val audioIndex = audioRates.indexOf(store.audioBitrateKbps).let { if (it < 0) 0 else it }
        setDropdownChoices(audioDropdown, audioLabels, audioIndex)
        audioDropdown.setOnItemClickListener { _, _, position, _ ->
            if (position !in audioRates.indices) return@setOnItemClickListener
            SettingsStore(this).audioBitrateKbps = audioRates[position]
            showEncoderInfo()
        }
        val gps = findViewById<MaterialSwitch>(R.id.gps)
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
        val rawTemperatures = findViewById<MaterialSwitch>(R.id.raw_temperatures)
        rawTemperatures.text = S("Save raw temperatures")
        rawTemperatures.isChecked = store.rawTemperatures
        findViewById<TextView>(R.id.raw_temperatures_note).text =
            S("Also saves the temperatures from a thermal camera, in a file named with the take.")
        rawTemperatures.setOnCheckedChangeListener { _, checked ->
            SettingsStore(this).rawTemperatures = checked
        }
        findViewById<TextInputLayout>(R.id.orientation_layout).hint = S("Orientation")
        val orientationLabels = listOf(
            S("Landscape (either way)"),
            S("Landscape (locked while live)"),
            S("Portrait (either way)"),
            S("Portrait (locked while live)"),
            S("Any (follow sensor)"),
            S("Any (locked while live)"),
            S("Match the external display"),
        )
        val orientation = findViewById<MaterialAutoCompleteTextView>(R.id.orientation)
        val orientationIndex = orientationModes.indexOf(store.orientationMode).let { if (it < 0) 0 else it }
        setDropdownChoices(orientation, orientationLabels, orientationIndex)
        orientation.setOnItemClickListener { _, _, position, _ ->
            if (position !in orientationModes.indices) return@setOnItemClickListener
            SettingsStore(this).orientationMode = orientationModes[position]
        }
        showEncoderInfo()
    }

    private fun wireAdvancedCameras(store: SettingsStore, front: MaterialSwitch) {
        val advanced = findViewById<MaterialSwitch>(R.id.advanced)
        advanced.text = S("Advanced cameras")
        advanced.isChecked = store.advancedCameras
        val pickLayout = findViewById<TextInputLayout>(R.id.camera_pick_layout)
        pickLayout.hint = S("Camera button")
        val pick = findViewById<MaterialAutoCompleteTextView>(R.id.camera_pick)
        val pickModes = listOf(CAMERA_PICK_PICK, CAMERA_PICK_CYCLE)
        val pickLabels = listOf(S("Open a list"), S("Cycle"))
        val pickIndex = pickModes.indexOf(store.cameraPick).let { if (it < 0) 0 else it }
        setDropdownChoices(pick, pickLabels, pickIndex)
        pick.setOnItemClickListener { _, _, position, _ ->
            if (position !in pickModes.indices) return@setOnItemClickListener
            SettingsStore(this).cameraPick = pickModes[position]
        }
        val rear = findViewById<MaterialSwitch>(R.id.rear_one)
        rear.text = S("Rear lenses as one camera")
        rear.isChecked = store.rearLensesAsOne
        val note = findViewById<TextView>(R.id.advanced_note)
        note.text = S("One rear camera keeps zoom across the rear lenses. Each lens keeps zoom on the lens you pick.")
        fun showAdvanced(on: Boolean) {
            val visibility = if (on) View.VISIBLE else View.GONE
            pickLayout.visibility = visibility
            rear.visibility = visibility
            note.visibility = visibility
            applyFrontEnabled()
        }
        showAdvanced(store.advancedCameras)
        advanced.setOnCheckedChangeListener { _, checked ->
            val prefs = SettingsStore(this)
            prefs.advancedCameras = checked
            if (advanced.isChecked != prefs.advancedCameras) advanced.isChecked = prefs.advancedCameras
            showAdvanced(prefs.advancedCameras)
            service?.applyCameraSettings()
        }
        rear.setOnCheckedChangeListener { _, checked ->
            val prefs = SettingsStore(this)
            prefs.rearLensesAsOne = checked
            if (rear.isChecked != prefs.rearLensesAsOne) rear.isChecked = prefs.rearLensesAsOne
            applyFrontEnabled()
        }
        front.setOnCheckedChangeListener { _, checked ->
            val prefs = SettingsStore(this)
            if (service?.writingFrames() == true || eachLensSelected(prefs.advancedCameras, prefs.rearLensesAsOne)) {
                if (front.isChecked != prefs.preferFront) front.isChecked = prefs.preferFront
                return@setOnCheckedChangeListener
            }
            service?.selectLens(checked, prefs.rearIntrinsic, breakSpan = false)
            if (service == null) prefs.preferFront = checked
        }
    }

    private fun applyFrontEnabled() {
        val prefs = SettingsStore(this)
        val front = findViewById<MaterialSwitch>(R.id.front)
        val each = eachLensSelected(prefs.advancedCameras, prefs.rearLensesAsOne)
        front.isEnabled = service?.writingFrames() != true && !each
    }

    private fun setDropdownChoices(
        dropdown: MaterialAutoCompleteTextView,
        labels: List<String>,
        selectedIndex: Int,
    ) {
        dropdown.setSimpleItems(labels.toTypedArray())
        if (labels.isNotEmpty()) {
            dropdown.setText(labels[selectedIndex.coerceIn(labels.indices)], false)
        }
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
        val dropdown = codecDropdown ?: return
        val labels = codecs.map { codecLabel(it) }
        val prefs = SettingsStore(this)
        val pick = codecOrDefault(prefs.videoCodec, codecChoices)
        if (pick != prefs.videoCodec) prefs.videoCodec = pick
        val index = codecs.indexOf(pick).let { if (it < 0) 0 else it }
        setDropdownChoices(dropdown, labels, index)
        refreshRateChoices(prefs)
        showEncoderInfo()
    }

    private fun refreshRateChoices(prefs: SettingsStore) {
        val dropdown = rateDropdown ?: return
        val codec = codecOrDefault(prefs.videoCodec, codecChoices)
        val choice = codecChoices.firstOrNull { it.codec == codec }
        val supported = if (choice == null) setOf("vbr") else supportedRateModes(choice.name, choice.mime)
        rateModes = rateModesOffered(supported)
        val labels = rateModes.map { rateLabel(it) }
        val pick = if (prefs.rateControl in rateModes) prefs.rateControl else rateModes.first()
        if (pick != prefs.rateControl) prefs.rateControl = pick
        val index = rateModes.indexOf(pick).coerceAtLeast(0)
        setDropdownChoices(dropdown, labels, index)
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
