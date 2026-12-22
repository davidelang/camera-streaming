package com.davidlang.cameracast

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.MediaRouter
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.concurrent.Executors

class CastSetupActivity : AppCompatActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var hotspot: CastHotspot
    private lateinit var discovery: CastDiscovery
    private var host: String? = null
    private var boundNetwork: Network? = null
    private var client: CastSetupClient? = null
    private var snapshot: CastSetupSnapshot? = null
    private var chosen: CastScanChoice? = null
    private var pendingConfirmSsid: String? = null
    private var pendingName: String? = null
    private var hotspotPath = false
    private var waitingForManualHotspot = false
    @Volatile
    private var renameKeepLooking = false
    private var setupGeneration = 0
    private var askedScanForJoin = false
    private var lanSaveAcknowledged = false
    private var pendingFailedTarget: String? = null
    private var pendingFailedSavedBefore: List<CastSavedNetwork>? = null
    private var pendingFailedSetupSsid: String? = null
    private val watchScanWait = Object()
    private var watchScanAnswered = false
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (hotspot.hasScanPermission()) {
            startHotspotJoin()
        } else {
            showManualSteps()
        }
    }
    private val scanPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        joinChosenNetwork()
    }
    private val watchPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        synchronized(watchScanWait) {
            watchScanAnswered = true
            watchScanWait.notifyAll()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_cast_setup)
        padForSystemBars(findViewById(R.id.app_bar), findViewById(R.id.content))
        hotspot = CastHotspotSession.obtain(this)
        discovery = CastDiscovery(this)
        findViewById<MaterialToolbar>(R.id.close).apply {
            title = S("Chromecast setup")
            navigationContentDescription = S("Close")
            setNavigationOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.intro).text =
            S("Join the Chromecast setup network, or find a Chromecast already on this phone's network. If Android says the setup network has no internet, stay connected.")
        findViewById<MaterialButton>(R.id.join_hotspot).apply {
            text = S("Join the setup network")
            setOnClickListener { beginHotspot() }
        }
        findViewById<MaterialButton>(R.id.find_lan).apply {
            text = S("Find on this network")
            setOnClickListener { beginLan() }
        }
        findViewById<TextInputLayout>(R.id.address_layout).hint = S("Chromecast address")
        findViewById<MaterialButton>(R.id.reach_address).apply {
            text = S("Reach this address")
            setOnClickListener { reachTypedAddress() }
        }
        findViewById<MaterialButton>(R.id.open_wifi).apply {
            text = S("Open Wi-Fi settings")
            setOnClickListener { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        }
        findViewById<TextView>(R.id.manual_steps).text =
            S("Open Wi-Fi settings, connect to the Chromecast setup network, and stay connected if Android says it has no internet. Then return here.")
        findViewById<TextView>(R.id.scanned_heading).text = S("Networks the Chromecast sees")
        findViewById<TextView>(R.id.saved_heading).text = S("Saved networks")
        findViewById<TextInputLayout>(R.id.name_layout).hint = S("Chromecast name")
        findViewById<MaterialButton>(R.id.save_name).apply {
            text = S("Save the name")
            setOnClickListener { saveName() }
        }
        findViewById<TextInputLayout>(R.id.hidden_ssid_layout).hint = S("Hidden network name")
        findViewById<TextInputLayout>(R.id.password_layout).hint = S("Wi-Fi password")
        findViewById<MaterialButton>(R.id.join_wifi).apply {
            text = S("Join this network")
            setOnClickListener { joinChosenNetwork() }
        }
        findViewById<MaterialButton>(R.id.join_hidden).apply {
            text = S("Join the hidden network")
            setOnClickListener { joinHiddenNetwork() }
        }
        findViewById<MaterialButton>(R.id.confirm_join).apply {
            text = S("The Chromecast is on that network")
            setOnClickListener { confirmLanJoin() }
        }
        resumeHeldHotspot()
    }

    override fun onResume() {
        super.onResume()
        if (waitingForManualHotspot) {
            val network = hotspot.currentHotspotNetwork()
            if (network != null) {
                waitingForManualHotspot = false
                renameKeepLooking = false
                hotspot.bind(network)
                val failedTarget = pendingFailedTarget
                if (failedTarget != null) {
                    val savedBefore = pendingFailedSavedBefore
                    val setupSsid = pendingFailedSetupSsid.orEmpty()
                    pendingFailedTarget = null
                    pendingFailedSavedBefore = null
                    pendingFailedSetupSsid = null
                    val generation = setupGeneration
                    status(S("Reading the Chromecast."))
                    worker.execute {
                        finishFailedLanCleanup(failedTarget, setupSsid, savedBefore, network, generation)
                    }
                } else {
                    reach(hotspot.addressOn(network), network, hotspotPath = true)
                }
            }
        }
    }

    override fun onDestroy() {
        discovery.stop()
        if (isChangingConfigurations) {
            hotspot.clearJoinListeners()
        } else {
            CastHotspotSession.release()
        }
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun resumeHeldHotspot() {
        val held = hotspot.bound
        if (held != null) {
            hotspotPath = true
            hotspot.bind(held)
            reach(hotspot.addressOn(held), held, hotspotPath = true)
            return
        }
        if (!hotspot.hasSpecifierRequest()) return
        hotspotPath = true
        status(S("Joining the Chromecast setup network."))
        hotspot.listenForJoin(
            onReady = { network ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    reach(hotspot.addressOn(network), network, hotspotPath = true)
                }
            },
            onFail = {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    showManualSteps()
                }
            },
        )
    }

    private fun beginHotspot() {
        setupGeneration++
        discovery.stop()
        hotspotPath = true
        hideManualSteps()
        val already = hotspot.currentHotspotNetwork()
        if (already != null) {
            hotspot.bind(already)
            reach(hotspot.addressOn(already), already, hotspotPath = true)
            return
        }
        val needed = ArrayList<String>()
        needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) {
            needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (!hotspot.hasScanPermission()) {
            permissionLauncher.launch(needed.toTypedArray())
            return
        }
        startHotspotJoin()
    }

    private fun startHotspotJoin() {
        val scanGeneration = setupGeneration
        worker.execute {
            val ssids = hotspot.nearbySsids()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!hotspotScanStillCurrent(scanGeneration, setupGeneration)) return@runOnUiThread
                val list = findViewById<LinearLayout>(R.id.ssid_list)
                list.removeAllViews()
                findViewById<LinearLayout>(R.id.lan_list).removeAllViews()
                if (ssids.isEmpty()) {
                    showManualSteps()
                    return@runOnUiThread
                }
                status(S("Pick the Chromecast setup network."))
                for (ssid in ssids) {
                    val button = MaterialButton(this)
                    button.text = ssid
                    button.setOnClickListener { joinSsid(ssid) }
                    list.addView(button)
                }
            }
        }
    }

    private fun joinSsid(ssid: String) {
        setupGeneration++
        status(S("Joining the Chromecast setup network."))
        findViewById<LinearLayout>(R.id.ssid_list).removeAllViews()
        val start = {
            hotspot.join(
                ssid,
                onReady = { network ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        reach(hotspot.addressOn(network), network, hotspotPath = true)
                    }
                },
                onFail = {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        showManualSteps()
                    }
                },
            )
        }
        if (Build.VERSION.SDK_INT >= 29) {
            start()
        } else {
            worker.execute { start() }
        }
    }

    private fun beginLan() {
        setupGeneration++
        hotspot.release()
        hotspotPath = false
        waitingForManualHotspot = false
        pendingFailedTarget = null
        pendingFailedSavedBefore = null
        pendingFailedSetupSsid = null
        hideManualSteps()
        client = null
        snapshot = null
        findViewById<LinearLayout>(R.id.ssid_list).removeAllViews()
        status(S("Looking for Chromecasts on this network."))
        discovery.start { devices ->
            runOnUiThread { showLan(devices) }
        }
    }

    private fun showLan(devices: List<CastLanDevice>) {
        val list = findViewById<LinearLayout>(R.id.lan_list)
        list.removeAllViews()
        for (device in devices) {
            val button = MaterialButton(this)
            button.text = if (device.model.isEmpty()) {
                S("%1\$s at %2\$s", device.name, device.address)
            } else {
                S("%1\$s, %2\$s, at %3\$s", device.name, device.model, device.address)
            }
            button.setOnClickListener { reach(device.address, null, hotspotPath = false) }
            list.addView(button)
        }
        if (devices.isEmpty()) {
            status(S("No Chromecast answered yet. You can type its address."))
        } else {
            status(S("Pick a Chromecast, or type its address."))
        }
    }

    private fun reachTypedAddress() {
        setupGeneration++
        val typed = findViewById<TextInputEditText>(R.id.address).text?.toString()?.trim().orEmpty()
        if (typed.isEmpty()) {
            status(S("Type the Chromecast address."))
            return
        }
        val hotspotNetwork = if (typed == CAST_HOTSPOT_ADDRESS || typed.startsWith("192.168.255.")) {
            hotspot.currentHotspotNetwork()
        } else {
            null
        }
        if (hotspotNetwork != null) {
            hotspot.bind(hotspotNetwork)
            reach(typed, hotspotNetwork, hotspotPath = true)
        } else {
            hotspot.release()
            reach(typed, null, hotspotPath = false)
        }
    }

    private fun reach(address: String, network: Network?, hotspotPath: Boolean) {
        this.host = address
        this.boundNetwork = network
        this.hotspotPath = hotspotPath
        status(S("Reading the Chromecast."))
        worker.execute {
            try {
                val next = CastSetupClient(address, network)
                val loaded = next.load()
                runOnUiThread {
                    client = next
                    snapshot = loaded
                    showSnapshot(loaded)
                    applyPendingName()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    val screenStillOpen = !isFinishing && !isDestroyed
                    if (!screenStillOpen) return@runOnUiThread
                    if (failedCastReadReleasesHotspot(this.hotspotPath, screenStillOpen)) {
                        hotspot.release()
                    }
                    status(S("The Chromecast did not answer."))
                }
            }
        }
    }

    private fun showSnapshot(snapshot: CastSetupSnapshot) {
        status(S("The Chromecast answered."))
        findViewById<TextView>(R.id.device).text = S(
            "Name %1\$s. Model %2\$s. Firmware %3\$s.",
            snapshot.info.name,
            snapshot.info.model,
            snapshot.info.firmware,
        )
        findViewById<TextInputLayout>(R.id.name_layout).visibility = View.VISIBLE
        findViewById<MaterialButton>(R.id.save_name).visibility = View.VISIBLE
        findViewById<TextInputEditText>(R.id.device_name).setText(pendingName ?: snapshot.info.name)
        findViewById<TextInputLayout>(R.id.hidden_ssid_layout).visibility = View.VISIBLE
        findViewById<MaterialButton>(R.id.join_hidden).visibility = View.VISIBLE
        showCastWarning(snapshot.info.name)
        val scannedHeading = findViewById<TextView>(R.id.scanned_heading)
        val scanned = findViewById<TextView>(R.id.scanned)
        scannedHeading.visibility = View.VISIBLE
        scanned.text = snapshot.scanned.joinToString("\n") { network ->
            if (network.secured) {
                S("%1\$s, signal %2\$d, secured", network.ssid, network.signal)
            } else {
                S("%1\$s, signal %2\$d, open", network.ssid, network.signal)
            }
        }
        val scannedList = findViewById<LinearLayout>(R.id.scanned_list)
        scannedList.removeAllViews()
        for (network in snapshot.scanned) {
            val button = MaterialButton(this)
            button.text = if (network.secured) {
                S("Join %1\$s", network.ssid)
            } else {
                S("Join open network %1\$s", network.ssid)
            }
            button.setOnClickListener { pickNetwork(network) }
            scannedList.addView(button)
        }
        showSaved(snapshot.saved, snapshot.join.ssid)
    }

    private fun showSaved(saved: List<CastSavedNetwork>, currentSsid: String) {
        val savedHeading = findViewById<TextView>(R.id.saved_heading)
        val savedList = findViewById<LinearLayout>(R.id.saved_list)
        savedList.removeAllViews()
        if (saved.isEmpty()) {
            savedHeading.visibility = View.GONE
        } else {
            savedHeading.visibility = View.VISIBLE
            for (entry in saved) {
                val button = MaterialButton(this)
                button.text = S("Forget %1\$s", entry.ssid)
                button.setOnClickListener { askForget(entry, currentSsid) }
                savedList.addView(button)
            }
        }
    }

    private fun showCastWarning(deviceName: String) {
        val warning = findViewById<TextView>(R.id.cast_warning)
        val remote = remoteLiveRoute(this)
        val routeName = selectedLiveRouteName(this)
        if (castWifiChangeWarns(remote, routeName, deviceName)) {
            warning.visibility = View.VISIBLE
            warning.text = S("This phone is casting to this Chromecast. Changing its Wi-Fi will drop that cast.")
        } else {
            warning.visibility = View.GONE
            warning.text = ""
        }
    }

    private fun pickNetwork(network: CastScanNetwork) {
        chosen = CastScanChoice(network.ssid, network.wpaAuth, network.wpaCipher, network.secured)
        findViewById<MaterialButton>(R.id.join_wifi).visibility = View.VISIBLE
        val passwordLayout = findViewById<TextInputLayout>(R.id.password_layout)
        if (network.secured) {
            passwordLayout.visibility = View.VISIBLE
            status(S("Enter the password for %1\$s.", network.ssid))
        } else {
            passwordLayout.visibility = View.GONE
            clearPassword()
            status(S("Join %1\$s.", network.ssid))
        }
    }

    private fun joinHiddenNetwork() {
        val ssid = findViewById<TextInputEditText>(R.id.hidden_ssid).text?.toString()?.trim().orEmpty()
        if (ssid.isEmpty()) {
            status(S("Type the hidden network name."))
            return
        }
        val scanned = snapshot?.scanned.orEmpty()
        val fromScan = scanChoiceForSsid(scanned, ssid)
        if (fromScan != null) {
            pickNetwork(
                CastScanNetwork(fromScan.ssid, 0, fromScan.secured, fromScan.wpaAuth, fromScan.wpaCipher),
            )
            return
        }
        chosen = hiddenScanChoice(ssid, passwordEntered = true)
        findViewById<TextInputLayout>(R.id.password_layout).visibility = View.VISIBLE
        findViewById<MaterialButton>(R.id.join_wifi).visibility = View.VISIBLE
        status(S("Enter the password for %1\$s. Leave it empty if the network is open.", ssid))
    }

    private fun joinChosenNetwork() {
        val choice = chosen ?: return
        val current = client ?: return
        if (!hotspot.hasScanPermission() && !askedScanForJoin) {
            askedScanForJoin = true
            val needed = ArrayList<String>()
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) {
                needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            scanPermissionLauncher.launch(needed.toTypedArray())
            return
        }
        val password = takePassword()
        val hidden = snapshot?.scanned?.none { it.ssid == choice.ssid } == true
        val resolved = if (hidden) {
            hiddenScanChoice(choice.ssid, passwordEntered = password.isNotEmpty())
        } else {
            choice
        }
        if (resolved.secured && password.isEmpty()) {
            status(S("Enter the password for %1\$s.", resolved.ssid))
            findViewById<TextInputLayout>(R.id.password_layout).visibility = View.VISIBLE
            return
        }
        val generation = setupGeneration
        status(S("Asking the Chromecast to join %1\$s.", resolved.ssid))
        worker.execute {
            val savedBefore = current.readConfiguredNetworks()
            if (!hotspotPath && savedBefore == null) {
                runOnUiThread {
                    if (generation != setupGeneration) return@runOnUiThread
                    status(S("The saved networks could not be read."))
                }
                return@execute
            }
            val join = current.readJoinState() ?: snapshot?.join
            val publicKey = join?.publicKey.orEmpty()
            val enc = if (resolved.secured) {
                if (publicKey.isEmpty()) {
                    runOnUiThread { status(S("The Chromecast did not give a key for the password.")) }
                    return@execute
                }
                try {
                    encryptCastWifiPassword(password, publicKey)
                } catch (_: Exception) {
                    runOnUiThread { status(S("The password could not be encrypted for this Chromecast.")) }
                    return@execute
                }
            } else {
                null
            }
            val body = buildConnectWifiBody(resolved.ssid, resolved.wpaAuth, resolved.wpaCipher, enc)
            if (body == null) {
                runOnUiThread { status(S("A secured network needs its password.")) }
                return@execute
            }
            if (hotspotPath) {
                finishHotspotJoin(current, resolved.ssid, body, generation)
            } else {
                finishLanJoin(current, resolved.ssid, body, savedBefore, generation)
            }
        }
    }

    private fun finishHotspotJoin(
        current: CastSetupClient,
        target: String,
        body: String,
        generation: Int,
    ) {
        current.connectWifi(body)
        val started = System.currentTimeMillis()
        var last: CastJoinState? = null
        while (true) {
            if (generation != setupGeneration) return
            val state = current.readJoinState()
            if (state != null) last = state
            val elapsed = System.currentTimeMillis() - started
            if (state != null && hotspotJoinSucceeded(state, target)) {
                val saved = current.saveWifi()
                val after = current.readJoinState() ?: state
                if (saved.status != 0 && saved.status !in 200..299 && after.setupState != 60) {
                    runOnUiThread {
                        if (generation != setupGeneration) return@runOnUiThread
                        status(S("The Chromecast joined %1\$s, but the network was not saved.", target))
                    }
                    return
                }
                val address = after.ipAddress
                val deviceName = after.name.ifEmpty { snapshot?.info?.name.orEmpty() }
                hotspot.release()
                val reached = reachAfterHotspotSave(address, deviceName, target)
                runOnUiThread {
                    if (generation != setupGeneration) return@runOnUiThread
                    hotspotPath = false
                    boundNetwork = null
                    if (reached != null) {
                        client = reached.client
                        snapshot = reached.snapshot
                        host = reached.address
                        showSaved(reached.snapshot.saved, reached.snapshot.join.ssid)
                    } else {
                        client = null
                        if (address.isNotEmpty()) host = address
                    }
                    status(
                        if (address.isEmpty()) {
                            S("The Chromecast joined %1\$s.", target)
                        } else {
                            S("The Chromecast joined %1\$s at %2\$s.", target, address)
                        },
                    )
                    applyNameAfterSave()
                }
                return
            }
            if (hotspotJoinFailed(state ?: last ?: CastJoinState("", false, "", "", 0, ""), target, elapsed)) {
                runOnUiThread {
                    if (generation != setupGeneration) return@runOnUiThread
                    status(S("The Chromecast could not join %1\$s. Nothing was saved.", target))
                }
                return
            }
            try {
                Thread.sleep(CAST_POLL_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun finishLanJoin(
        current: CastSetupClient,
        target: String,
        body: String,
        savedBefore: List<CastSavedNetwork>?,
        generation: Int,
    ) {
        val reply = current.connectWifiLan(body)
        val fate = lanRequestFate(reply.status, lostConnection = reply.status == 0)
        lanSaveAcknowledged = false
        if (fate != CastRequestFate.Refused) {
            lanSaveAcknowledged = saveWifiAcknowledged(current.saveWifi().status)
        }
        if (fate == CastRequestFate.Refused) {
            runOnUiThread {
                if (generation != setupGeneration) return@runOnUiThread
                status(S("The Chromecast refused the request to join %1\$s.", target))
            }
            return
        }
        val setupName = snapshot?.info?.name.orEmpty()
        val setupAddress = host.orEmpty()
        val canWatch = ensureScanPermissionToWatch()
        val deadline = System.currentTimeMillis() + CAST_LAN_SETUP_WATCH_MS
        var foundSsid: String? = null
        while (System.currentTimeMillis() < deadline) {
            if (generation != setupGeneration) return
            val confirmed = confirmOnReachableNetwork(target, setupName, setupAddress)
            if (confirmed != null) {
                finishConfirmedLanJoin(confirmed, target, generation)
                return
            }
            if (canWatch) {
                foundSsid = findSetupSsid(hotspot.nearbySsids(), setupName)
                if (foundSsid != null) {
                    recoverFailedLanJoin(target, foundSsid, savedBefore, generation)
                    return
                }
            }
            try {
                Thread.sleep(CAST_POLL_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
        if (generation != setupGeneration) return
        val confirmed = confirmOnReachableNetwork(target, setupName, setupAddress)
        if (confirmed != null) {
            finishConfirmedLanJoin(confirmed, target, generation)
            return
        }
        if (canWatch && foundSsid == null) {
            foundSsid = findSetupSsid(hotspot.nearbySsids(), setupName)
        }
        val watch = setupSsidWatchResult(hasScanPermission = canWatch, foundSsid = foundSsid)
        if (watch.ssid != null) {
            recoverFailedLanJoin(target, watch.ssid, savedBefore, generation)
            return
        }
        if (!lanJoinMayOfferSuccessConfirm(watch)) {
            runOnUiThread {
                if (generation != setupGeneration) return@runOnUiThread
                status(S("This phone cannot look for the Chromecast setup network, so a failed join cannot be checked."))
            }
            return
        }
        runOnUiThread {
            if (generation != setupGeneration) return@runOnUiThread
            pendingConfirmSsid = target
            findViewById<MaterialButton>(R.id.confirm_join).visibility = View.VISIBLE
            status(
                S(
                    "The Chromecast left this network to join %1\$s. If it could not join, it opens its setup network. Confirm if it is working on %1\$s.",
                    target,
                ),
            )
        }
    }

    private fun finishConfirmedLanJoin(
        confirmed: Pair<String, Network?>,
        target: String,
        generation: Int,
    ) {
        val saver = CastSetupClient(confirmed.first, confirmed.second)
        saver.ensurePort()
        lanSaveAcknowledged = saveWifiAcknowledged(saver.saveWifi().status)
        val after = saver.readJoinState()
        runOnUiThread {
            if (generation != setupGeneration) return@runOnUiThread
            client = saver
            host = confirmed.first
            boundNetwork = confirmed.second
            hotspotPath = false
            val address = after?.ipAddress.orEmpty().ifEmpty { confirmed.first }
            if (lanSaveAcknowledged) {
                status(S("The Chromecast joined %1\$s at %2\$s.", target, address))
            } else {
                status(S("The Chromecast joined %1\$s, but the network was not saved.", target))
            }
            applyNameAfterSave()
        }
    }

    private fun confirmOnReachableNetwork(
        target: String,
        setupName: String,
        setupAddress: String,
        searchLanAnyway: Boolean = false,
    ): Pair<String, Network?>? {
        val currentHost = host
        val currentNet = boundNetwork
        if (currentHost != null) {
            val state = CastSetupClient(currentHost, currentNet).readJoinState()
            if (state != null && lanJoinConfirmed(state, target, setupName, currentHost, setupAddress)) {
                return currentHost to currentNet
            }
        }
        val phoneSsid = hotspot.currentSsid()
        if (!searchLanAnyway && phoneSsid != target && phoneSsid != "<unknown ssid>") {
            return null
        }
        val found = waitForLanDevice()
        for (device in found) {
            if (!lanDeviceMatchesSetup(device.name, device.address, setupName, setupAddress)) continue
            val state = CastSetupClient(device.address, null).readJoinState()
            if (state != null && lanJoinConfirmed(state, target, setupName, device.address, setupAddress)) {
                return device.address to null
            }
        }
        return null
    }

    private fun reachAfterHotspotSave(
        address: String,
        deviceName: String,
        target: String,
    ): HotspotSaveReach? {
        val deadline = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < deadline) {
            if (address.isNotEmpty()) {
                val reached = loadIfJoined(address, target, deviceName)
                if (reached != null) return reached
            }
            try {
                Thread.sleep(CAST_POLL_MS)
            } catch (_: InterruptedException) {
                return null
            }
        }
        val found = waitForLanDevice()
        for (device in found) {
            if (!lanDeviceMatchesSetup(device.name, device.address, deviceName, address)) continue
            val reached = loadIfJoined(device.address, target, deviceName)
            if (reached != null) return reached
        }
        if (address.isNotEmpty()) {
            return loadIfJoined(address, target, deviceName)
        }
        return null
    }

    private fun loadIfJoined(address: String, target: String, deviceName: String): HotspotSaveReach? {
        return try {
            val next = CastSetupClient(address, null)
            val state = next.readJoinState() ?: return null
            if (!lanJoinConfirmed(state, target, deviceName, address, address)) return null
            HotspotSaveReach(address, next, next.load())
        } catch (_: Exception) {
            null
        }
    }

    private fun waitForLanDevice(): List<CastLanDevice> {
        val found = ArrayList<CastLanDevice>()
        val done = Object()
        discovery.start { devices ->
            synchronized(done) {
                found.clear()
                found.addAll(devices)
                done.notifyAll()
            }
        }
        val deadline = System.currentTimeMillis() + 12_000L
        val result: List<CastLanDevice>
        var interrupted = false
        synchronized(done) {
            while (System.currentTimeMillis() < deadline) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                try {
                    done.wait(left)
                } catch (_: InterruptedException) {
                    interrupted = true
                    break
                }
            }
        }
        if (!interrupted) {
            discovery.stopListening()
            synchronized(done) {
                while (discovery.resolvePending()) {
                    try {
                        done.wait(200L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                result = found.toList()
            }
        } else {
            synchronized(done) {
                result = found.toList()
            }
        }
        discovery.stop()
        return result
    }

    private fun ensureScanPermissionToWatch(): Boolean {
        if (canWatchSetupSsid(hotspot.hasScanPermission())) return true
        synchronized(watchScanWait) {
            watchScanAnswered = false
        }
        runOnUiThread {
            val needed = ArrayList<String>()
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) {
                needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            watchPermissionLauncher.launch(needed.toTypedArray())
        }
        synchronized(watchScanWait) {
            val deadline = System.currentTimeMillis() + 60_000L
            while (!watchScanAnswered && System.currentTimeMillis() < deadline) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                try {
                    watchScanWait.wait(left)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        return canWatchSetupSsid(hotspot.hasScanPermission())
    }

    private fun recoverFailedLanJoin(
        target: String,
        setupSsid: String,
        savedBefore: List<CastSavedNetwork>?,
        generation: Int,
    ) {
        runOnUiThread {
            if (generation != setupGeneration) return@runOnUiThread
            status(S("The Chromecast could not join %1\$s and reappeared as %2\$s.", target, setupSsid))
        }
        val joined = joinSetupAndWait(setupSsid, generation)
        if (generation != setupGeneration) return
        if (!joined) {
            pendingFailedTarget = target
            pendingFailedSavedBefore = savedBefore
            pendingFailedSetupSsid = setupSsid
            runOnUiThread {
                if (generation != setupGeneration) return@runOnUiThread
                showManualSteps()
                status(
                    S(
                        "The Chromecast could not join %1\$s and reappeared as %2\$s. Join that setup network to continue.",
                        target,
                        setupSsid,
                    ),
                )
            }
            return
        }
        val network = hotspot.bound ?: hotspot.currentHotspotNetwork()
        finishFailedLanCleanup(target, setupSsid, savedBefore, network, generation)
    }

    private fun finishFailedLanCleanup(
        target: String,
        setupSsid: String,
        savedBefore: List<CastSavedNetwork>?,
        network: Network?,
        generation: Int,
    ) {
        val address = hotspot.addressOn(network)
        val recover = CastSetupClient(address, network)
        val listed = recover.readConfiguredNetworks()
        if (listed == null || savedBefore == null) {
            runOnUiThread {
                if (generation != setupGeneration) return@runOnUiThread
                client = recover
                host = address
                boundNetwork = network
                hotspotPath = true
                status(
                    S(
                        "The Chromecast could not join %1\$s and reappeared as %2\$s. The saved networks could not be read.",
                        target,
                        setupSsid,
                    ),
                )
            }
            return
        }
        if (shouldForgetFailedJoin(attemptFailed = true, target, savedBefore)) {
            val wpaId = savedWpaId(listed, target)
            if (wpaId != null) {
                recover.forgetWifi(wpaId)
            }
        }
        val again = recover.readConfiguredNetworks()
        val loaded = try {
            recover.load()
        } catch (_: Exception) {
            null
        }
        runOnUiThread {
            if (generation != setupGeneration) return@runOnUiThread
            client = recover
            host = address
            boundNetwork = network
            hotspotPath = true
            if (loaded != null) {
                snapshot = loaded
                showSnapshot(loaded)
            } else if (again != null) {
                showSaved(again, "")
            }
            status(S("The Chromecast could not join %1\$s and reappeared as %2\$s.", target, setupSsid))
        }
    }

    private fun joinSetupAndWait(ssid: String, generation: Int): Boolean {
        val done = Object()
        var finished = false
        var ok = false
        val start = {
            hotspot.join(
                ssid,
                onReady = {
                    synchronized(done) {
                        ok = true
                        finished = true
                        done.notifyAll()
                    }
                },
                onFail = {
                    synchronized(done) {
                        ok = false
                        finished = true
                        done.notifyAll()
                    }
                },
            )
        }
        if (Build.VERSION.SDK_INT >= 29) {
            runOnUiThread { start() }
        } else {
            start()
        }
        synchronized(done) {
            while (!finished) {
                if (generation != setupGeneration) return false
                try {
                    done.wait(CAST_POLL_MS)
                } catch (_: InterruptedException) {
                    return false
                }
            }
        }
        return ok
    }

    private fun confirmLanJoin() {
        val target = pendingConfirmSsid ?: return
        pendingConfirmSsid = null
        findViewById<MaterialButton>(R.id.confirm_join).visibility = View.GONE
        val generation = setupGeneration
        val setupName = snapshot?.info?.name.orEmpty()
        val setupAddress = host.orEmpty()
        worker.execute {
            var confirmed: Pair<String, Network?>? = null
            val deadline = System.currentTimeMillis() + 20_000L
            while (confirmed == null && System.currentTimeMillis() < deadline) {
                if (generation != setupGeneration) return@execute
                confirmed = confirmOnReachableNetwork(
                    target,
                    setupName,
                    setupAddress,
                    searchLanAnyway = true,
                )
                if (confirmed != null) break
                try {
                    Thread.sleep(CAST_POLL_MS)
                } catch (_: InterruptedException) {
                    return@execute
                }
            }
            var saver: CastSetupClient? = null
            var saved = false
            if (confirmed != null) {
                saver = CastSetupClient(confirmed.first, confirmed.second)
                saver.ensurePort()
                saved = saveWifiAcknowledged(saver.saveWifi().status)
                lanSaveAcknowledged = saved
            } else {
                lanSaveAcknowledged = false
            }
            val reached = confirmed
            val saverClient = saver
            runOnUiThread {
                if (generation != setupGeneration) return@runOnUiThread
                if (reached != null && saverClient != null) {
                    client = saverClient
                    host = reached.first
                    boundNetwork = reached.second
                    hotspotPath = false
                }
                if (saved) {
                    status(S("The Chromecast joined %1\$s.", target))
                } else {
                    status(S("The Chromecast joined %1\$s, but the network was not saved.", target))
                }
                applyNameAfterSave()
            }
        }
    }

    private fun saveName() {
        val current = snapshot?.info?.name.orEmpty()
        val wanted = findViewById<TextInputEditText>(R.id.device_name).text?.toString().orEmpty()
        val send = nameToSend(current, wanted) ?: run {
            status(S("The name is unchanged."))
            return
        }
        applyName(send)
    }

    private fun applyPendingName() {
        val current = snapshot?.info?.name.orEmpty()
        val wanted = findViewById<TextInputEditText>(R.id.device_name).text?.toString().orEmpty()
        val send = nameToSend(current, wanted) ?: return
        applyName(send)
    }

    private fun applyNameAfterSave() {
        val current = snapshot?.info?.name.orEmpty()
        val wanted = findViewById<TextInputEditText>(R.id.device_name).text?.toString().orEmpty()
        val send = nameToSend(current, wanted) ?: pendingName?.let { nameToSend(current, it) } ?: return
        applyName(send)
    }

    private fun applyName(name: String) {
        pendingName = name
        val current = client
        val generation = setupGeneration
        worker.execute {
            val reachable = current?.readJoinState()
            if (current != null && reachable != null) {
                val reply = current.setName(name)
                val fate = lanRequestFate(reply.status, lostConnection = reply.status == 0)
                if (fate == CastRequestFate.Answered || (hotspotPath && fate == CastRequestFate.LostConnection)) {
                    if (hotspotPath) {
                        rejoinRenamedHotspot(name, generation)
                    } else {
                        val after = current.readJoinState()
                        runOnUiThread {
                            if (generation != setupGeneration) return@runOnUiThread
                            if (after != null) {
                                snapshot = snapshot?.copy(info = snapshot!!.info.copy(name = after.name.ifEmpty { name }))
                                findViewById<TextView>(R.id.device).text = S(
                                    "Name %1\$s. Model %2\$s. Firmware %3\$s.",
                                    after.name.ifEmpty { name },
                                    snapshot?.info?.model.orEmpty(),
                                    snapshot?.info?.firmware.orEmpty(),
                                )
                            }
                            pendingName = null
                            status(S("The Chromecast name is %1\$s.", name))
                        }
                    }
                    return@execute
                }
            }
            runOnUiThread {
                if (generation != setupGeneration) return@runOnUiThread
                status(S("The Chromecast could not be reached to set the name %1\$s.", name))
            }
        }
    }

    private fun rejoinRenamedHotspot(name: String, generation: Int) {
        var showedManual = false
        try {
            while (generation == setupGeneration) {
                if (showedManual && !renameKeepLooking) return
                val nearby = if (hotspot.hasScanPermission()) hotspot.nearbySsids() else emptyList()
                if (showedManual && !renameKeepLooking) return
                val ssid = findSetupSsid(nearby, name)
                if (ssid == null) {
                    if (!showedManual) {
                        showedManual = true
                        renameKeepLooking = true
                        runOnUiThread {
                            if (generation != setupGeneration) return@runOnUiThread
                            showManualSteps()
                        }
                    }
                    try {
                        Thread.sleep(CAST_POLL_MS)
                    } catch (_: InterruptedException) {
                        return
                    }
                    continue
                }
                val joined = joinSetupAndWait(ssid, generation)
                if (generation != setupGeneration) return
                if (!joined) {
                    runOnUiThread {
                        if (generation != setupGeneration) return@runOnUiThread
                        showManualSteps()
                        status(S("The Chromecast was renamed. Reconnect to %1\$s and continue.", ssid))
                    }
                    return
                }
                val network = hotspot.bound ?: hotspot.currentHotspotNetwork()
                val address = hotspot.addressOn(network)
                runOnUiThread {
                    if (generation != setupGeneration) return@runOnUiThread
                    hideManualSteps()
                    status(S("The Chromecast was renamed. Setup continues on %1\$s.", ssid))
                    pendingName = null
                    reach(address, network, hotspotPath = true)
                }
                return
            }
        } finally {
            renameKeepLooking = false
        }
    }

    private fun askForget(entry: CastSavedNetwork, currentSsid: String) {
        val inUse = forgottenNetworkInUse(entry.ssid, currentSsid)
        val message = if (inUse) {
            S(
                "Forget %1\$s? It is the network this Chromecast is using, so the Chromecast may open its setup network.",
                entry.ssid,
            )
        } else {
            S("Forget %1\$s?", entry.ssid)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton(S("Forget")) { _, _ -> forgetNetwork(entry, inUse) }
            .setNegativeButton(S("Cancel"), null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isAllCaps = false
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isAllCaps = false
    }

    private fun forgetNetwork(entry: CastSavedNetwork, inUse: Boolean) {
        val current = client ?: return
        val generation = setupGeneration
        status(S("Forgetting %1\$s.", entry.ssid))
        worker.execute {
            val reply = current.forgetWifi(entry.wpaId)
            val fate = lanRequestFate(reply.status, lostConnection = reply.status == 0)
            if (fate == CastRequestFate.LostConnection || (inUse && fate != CastRequestFate.Answered)) {
                runOnUiThread {
                    if (generation != setupGeneration) return@runOnUiThread
                    showSaved(emptyList(), "")
                    showManualSteps()
                    status(
                        S(
                            "The Chromecast stopped answering after forgetting %1\$s. It may have opened its setup network.",
                            entry.ssid,
                        ),
                    )
                }
                return@execute
            }
            if (fate == CastRequestFate.Refused) {
                runOnUiThread {
                    if (generation != setupGeneration) return@runOnUiThread
                    status(S("The Chromecast refused to forget %1\$s.", entry.ssid))
                }
                return@execute
            }
            val listed = current.readConfiguredNetworks()
            val join = current.readJoinState()
            runOnUiThread {
                if (generation != setupGeneration) return@runOnUiThread
                if (listed == null) {
                    status(S("The saved networks could not be read."))
                    return@runOnUiThread
                }
                snapshot = snapshot?.copy(saved = listed, join = join ?: snapshot!!.join)
                showSaved(listed, join?.ssid.orEmpty())
                status(S("The saved networks were read again."))
            }
        }
    }

    private fun takePassword(): String {
        val field = findViewById<TextInputEditText>(R.id.wifi_password)
        val value = field.text?.toString().orEmpty()
        field.setText("")
        return value
    }

    private fun clearPassword() {
        findViewById<TextInputEditText>(R.id.wifi_password).setText("")
    }

    private fun showManualSteps() {
        waitingForManualHotspot = true
        findViewById<TextView>(R.id.manual_steps).visibility = View.VISIBLE
        findViewById<MaterialButton>(R.id.open_wifi).visibility = View.VISIBLE
        status(S("This phone could not join the setup network from the app."))
    }

    private fun hideManualSteps() {
        waitingForManualHotspot = false
        renameKeepLooking = false
        findViewById<TextView>(R.id.manual_steps).visibility = View.GONE
        findViewById<MaterialButton>(R.id.open_wifi).visibility = View.GONE
    }

    private fun status(text: String) {
        findViewById<TextView>(R.id.status).text = text
    }
}

/** Same fact MainActivity.remoteLiveRoute uses. This screen only reads it. */
internal fun remoteLiveRoute(context: Context): Boolean {
    val router = context.getSystemService(Context.MEDIA_ROUTER_SERVICE) as MediaRouter
    val route = router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO) ?: return false
    if (route.playbackType != MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE) return false
    return (route.supportedTypes and MediaRouter.ROUTE_TYPE_LIVE_VIDEO) != 0
}

internal fun selectedLiveRouteName(context: Context): String {
    val router = context.getSystemService(Context.MEDIA_ROUTER_SERVICE) as MediaRouter
    val route = router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO) ?: return ""
    return route.name?.toString().orEmpty()
}

private data class HotspotSaveReach(
    val address: String,
    val client: CastSetupClient,
    val snapshot: CastSetupSnapshot,
)
