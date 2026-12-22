package com.davidlang.cameracast

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.Inet4Address

internal class CastHotspot(private val context: Context) {
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var callback: ConnectivityManager.NetworkCallback? = null
    var bound: Network? = null
        private set

    fun scanPermission(): String {
        return if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
    }

    fun hasScanPermission(): Boolean {
        val needed = scanPermission()
        if (ContextCompat.checkSelfPermission(context, needed) == PackageManager.PERMISSION_GRANTED) {
            return true
        }
        if (Build.VERSION.SDK_INT < 33) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        }
        return false
    }

    fun nearbySsids(): List<String> {
        if (!hasScanPermission()) return emptyList()
        return try {
            @Suppress("DEPRECATION")
            wifi.startScan()
            wifi.scanResults
                .mapNotNull { result ->
                    val ssid = result.SSID?.trim().orEmpty()
                    if (ssid.isEmpty() || ssid == "<unknown ssid>") null else ssid
                }
                .distinct()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun currentHotspotNetwork(): Network? {
        for (network in connectivity.allNetworks) {
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val link = connectivity.getLinkProperties(network) ?: continue
            if (linkLooksLikeHotspot(link)) return network
        }
        return null
    }

    fun addressOn(network: Network?): String {
        val link = network?.let { connectivity.getLinkProperties(it) }
        val gateway = link?.routes
            ?.mapNotNull { route -> (route.gateway as? Inet4Address)?.hostAddress }
            ?.firstOrNull { it != "0.0.0.0" }
        val dhcp = dhcpServer()
        return chromecastAddressFromLink(gateway ?: dhcp)
    }

    fun bind(network: Network) {
        connectivity.bindProcessToNetwork(network)
        bound = network
    }

    fun release() {
        callback?.let {
            try {
                connectivity.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        callback = null
        if (bound != null) {
            connectivity.bindProcessToNetwork(null)
            bound = null
        }
    }

    fun join(ssid: String, onReady: (Network) -> Unit, onFail: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) {
            joinSpecifier(ssid, onReady, onFail)
        } else {
            joinLegacy(ssid, onReady, onFail)
        }
    }

    private fun joinSpecifier(ssid: String, onReady: (Network) -> Unit, onFail: () -> Unit) {
        releaseCallbackOnly()
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val next = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                bind(network)
                onReady(network)
            }

            override fun onUnavailable() {
                onFail()
            }
        }
        callback = next
        try {
            connectivity.requestNetwork(request, next)
        } catch (_: Exception) {
            onFail()
        }
    }

    @Suppress("DEPRECATION")
    private fun joinLegacy(ssid: String, onReady: (Network) -> Unit, onFail: () -> Unit) {
        try {
            val quoted = "\"$ssid\""
            val existing = wifi.configuredNetworks?.firstOrNull { it.SSID == quoted }
            val id = existing?.networkId ?: wifi.addNetwork(
                WifiConfiguration().apply {
                    SSID = quoted
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                },
            )
            if (id < 0) {
                onFail()
                return
            }
            wifi.disconnect()
            wifi.enableNetwork(id, true)
            wifi.reconnect()
            val network = waitForHotspot()
            if (network == null) {
                onFail()
                return
            }
            bind(network)
            onReady(network)
        } catch (_: Exception) {
            onFail()
        }
    }

    private fun waitForHotspot(): Network? {
        repeat(20) {
            currentHotspotNetwork()?.let { return it }
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
                return null
            }
        }
        return currentHotspotNetwork()
    }

    private fun releaseCallbackOnly() {
        callback?.let {
            try {
                connectivity.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        callback = null
    }

    @Suppress("DEPRECATION")
    private fun dhcpServer(): String? {
        return try {
            val server = wifi.dhcpInfo?.serverAddress ?: return null
            if (server == 0) return null
            ipv4FromLittleEndian(server)
        } catch (_: Exception) {
            null
        }
    }
}

internal fun linkLooksLikeHotspot(link: LinkProperties): Boolean {
    return link.linkAddresses.any { address ->
        val host = (address.address as? Inet4Address)?.hostAddress ?: return@any false
        host.startsWith("192.168.255.")
    }
}

internal fun ipv4FromLittleEndian(value: Int): String {
    return "${value and 0xff}.${value shr 8 and 0xff}.${value shr 16 and 0xff}.${value shr 24 and 0xff}"
}
