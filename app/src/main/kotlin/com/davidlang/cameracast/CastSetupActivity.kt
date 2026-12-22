package com.davidlang.cameracast

import android.Manifest
import android.content.Intent
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.concurrent.Executors

class CastSetupActivity : AppCompatActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var hotspot: CastHotspot
    private lateinit var discovery: CastDiscovery
    private var host: String? = null
    private var hotspotPath = false
    private var waitingForManualHotspot = false
    private var setupGeneration = 0
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (hotspot.hasScanPermission()) {
            startHotspotJoin()
        } else {
            showManualSteps()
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
        resumeHeldHotspot()
    }

    override fun onResume() {
        super.onResume()
        if (waitingForManualHotspot) {
            val network = hotspot.currentHotspotNetwork()
            if (network != null) {
                waitingForManualHotspot = false
                hotspot.bind(network)
                reach(hotspot.addressOn(network), network, hotspotPath = true)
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
        hideManualSteps()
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
        this.hotspotPath = hotspotPath
        status(S("Reading the Chromecast."))
        worker.execute {
            try {
                val snapshot = CastSetupClient(address, network).load()
                runOnUiThread { showSnapshot(snapshot) }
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
        val savedHeading = findViewById<TextView>(R.id.saved_heading)
        val saved = findViewById<TextView>(R.id.saved)
        if (snapshot.saved.isEmpty()) {
            savedHeading.visibility = View.GONE
            saved.text = ""
        } else {
            savedHeading.visibility = View.VISIBLE
            saved.text = snapshot.saved.joinToString("\n") { it.ssid }
        }
    }

    private fun showManualSteps() {
        waitingForManualHotspot = true
        findViewById<TextView>(R.id.manual_steps).visibility = View.VISIBLE
        findViewById<MaterialButton>(R.id.open_wifi).visibility = View.VISIBLE
        status(S("This phone could not join the setup network from the app."))
    }

    private fun hideManualSteps() {
        waitingForManualHotspot = false
        findViewById<TextView>(R.id.manual_steps).visibility = View.GONE
        findViewById<MaterialButton>(R.id.open_wifi).visibility = View.GONE
    }

    private fun status(text: String) {
        findViewById<TextView>(R.id.status).text = text
    }
}
