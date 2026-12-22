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
    private val resolveLock = Any()
    private val pendingResolves = ArrayDeque<NsdServiceInfo>()
    private var resolveActive = false
    private var onUpdate: ((List<CastLanDevice>) -> Unit)? = null
    private var discoveryGeneration = 0

    fun start(onUpdate: (List<CastLanDevice>) -> Unit) {
        stop()
        found.clear()
        this.onUpdate = onUpdate
        val generation = discoveryGeneration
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
                enqueueResolve(serviceInfo, generation)
            }
        }
        listener = next
        try {
            nsd.discoverServices("_googlecast._tcp.", NsdManager.PROTOCOL_DNS_SD, next)
        } catch (_: Exception) {
        }
    }

    fun stopListening() {
        listener?.let {
            try {
                nsd.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        listener = null
    }

    fun stop() {
        stopListening()
        onUpdate = null
        discoveryGeneration++
        synchronized(resolveLock) {
            pendingResolves.clear()
            resolveActive = false
        }
        if (lock.isHeld) {
            try {
                lock.release()
            } catch (_: Exception) {
            }
        }
    }

    fun resolvePending(): Boolean {
        synchronized(resolveLock) {
            return resolveActive || pendingResolves.isNotEmpty()
        }
    }

    private fun enqueueResolve(serviceInfo: NsdServiceInfo, generation: Int) {
        val copy = NsdServiceInfo().apply {
            serviceName = serviceInfo.serviceName
            serviceType = serviceInfo.serviceType
        }
        synchronized(resolveLock) {
            if (generation != discoveryGeneration) return
            pendingResolves.addLast(copy)
            if (!resolveActive) resolveNextLocked(generation)
        }
    }

    private fun resolveNextLocked(generation: Int) {
        if (generation != discoveryGeneration) {
            pendingResolves.clear()
            resolveActive = false
            return
        }
        val next = pendingResolves.removeFirstOrNull()
        if (next == null) {
            resolveActive = false
            return
        }
        resolveActive = true
        try {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                        retryResolve(next, generation)
                        return
                    }
                    synchronized(resolveLock) { resolveNextLocked(generation) }
                }

                override fun onServiceResolved(resolved: NsdServiceInfo?) {
                    if (resolved != null && generation == discoveryGeneration) {
                        val host = resolved.host?.hostAddress
                        if (host != null) {
                            val attrs = resolved.attributes
                            val name = txt(attrs, "fn").ifEmpty { resolved.serviceName ?: host }
                            val model = txt(attrs, "md")
                            found[host] = CastLanDevice(name, model, host)
                            onUpdate?.invoke(found.values.toList())
                        }
                    }
                    synchronized(resolveLock) { resolveNextLocked(generation) }
                }
            })
        } catch (_: Exception) {
            resolveNextLocked(generation)
        }
    }

    private fun retryResolve(serviceInfo: NsdServiceInfo, generation: Int) {
        Thread {
            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
                synchronized(resolveLock) {
                    if (generation == discoveryGeneration) {
                        pendingResolves.addFirst(serviceInfo)
                        resolveActive = false
                        resolveNextLocked(generation)
                    }
                }
                return@Thread
            }
            synchronized(resolveLock) {
                if (generation != discoveryGeneration) return@synchronized
                pendingResolves.addFirst(serviceInfo)
                resolveActive = false
                resolveNextLocked(generation)
            }
        }.start()
    }

    private fun txt(attrs: Map<String, ByteArray>?, key: String): String {
        val bytes = attrs?.get(key) ?: return ""
        return String(bytes, Charsets.UTF_8)
    }
}
