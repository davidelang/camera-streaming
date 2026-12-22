package com.davidlang.cameracast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager

internal data class CastLanDevice(
    val name: String,
    val model: String,
    val address: String,
)

internal class CastDiscovery(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val lock = wifi.createMulticastLock("cameracast-cast").apply { setReferenceCounted(false) }
    private var listener: NsdManager.DiscoveryListener? = null
    private val found = LinkedHashMap<String, CastLanDevice>()

    fun start(onUpdate: (List<CastLanDevice>) -> Unit) {
        stop()
        found.clear()
        try {
            lock.acquire()
        } catch (_: Exception) {
        }
        val next = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null) return
                nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = Unit
                    override fun onServiceResolved(resolved: NsdServiceInfo?) {
                        if (resolved == null) return
                        val host = resolved.host?.hostAddress ?: return
                        val attrs = resolved.attributes
                        val name = txt(attrs, "fn").ifEmpty { resolved.serviceName ?: host }
                        val model = txt(attrs, "md")
                        found[host] = CastLanDevice(name, model, host)
                        onUpdate(found.values.toList())
                    }
                })
            }
        }
        listener = next
        try {
            nsd.discoverServices("_googlecast._tcp.", NsdManager.PROTOCOL_DNS_SD, next)
        } catch (_: Exception) {
        }
    }

    fun stop() {
        listener?.let {
            try {
                nsd.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        listener = null
        if (lock.isHeld) {
            try {
                lock.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun txt(attrs: Map<String, ByteArray>?, key: String): String {
        val bytes = attrs?.get(key) ?: return ""
        return String(bytes, Charsets.UTF_8)
    }
}
