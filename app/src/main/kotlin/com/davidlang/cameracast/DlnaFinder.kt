package com.davidlang.cameracast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

data class DetectedDlna(
    val id: String,
    val name: String,
    val controlUrl: String,
    val host: String,
)

/** Discovers UPnP MediaRenderer devices that expose AVTransport. */
class DlnaFinder(context: Context) {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val lock = wifi.createMulticastLock("cameracast-dlna").apply { setReferenceCounted(false) }
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val found = LinkedHashMap<String, DetectedDlna>()
    @Volatile var renderers: List<DetectedDlna> = emptyList()
        private set
    @Volatile private var running = false
    private var onUpdate: ((List<DetectedDlna>) -> Unit)? = null
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            io.execute { searchOnce() }
            main.postDelayed(this, 4_000L)
        }
    }

    fun start(onUpdate: (List<DetectedDlna>) -> Unit) {
        stop()
        this.onUpdate = onUpdate
        running = true
        try {
            lock.acquire()
        } catch (_: Exception) {
        }
        main.post(tick)
    }

    fun find(id: String): DetectedDlna? = renderers.firstOrNull { it.id == id }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        onUpdate = null
        if (lock.isHeld) {
            try {
                lock.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun searchOnce() {
        if (!running) return
        val locations = LinkedHashSet<String>()
        locations.addAll(ssdpSearch("urn:schemas-upnp-org:device:MediaRenderer:1"))
        locations.addAll(ssdpSearch("urn:schemas-upnp-org:service:AVTransport:1"))
        val next = LinkedHashMap<String, DetectedDlna>()
        for (location in locations) {
            val renderer = fetchRenderer(location) ?: continue
            next[renderer.id] = renderer
        }
        synchronized(found) {
            found.clear()
            found.putAll(next)
            renderers = found.values.toList()
        }
        val snapshot = renderers
        val callback = onUpdate
        if (callback != null) main.post { callback(snapshot) }
    }

    private fun ssdpSearch(st: String): List<String> {
        val out = ArrayList<String>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket(null)
            socket.reuseAddress = true
            socket.soTimeout = 250
            socket.bind(InetSocketAddress(0))
            val payload = (
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: $st\r\n" +
                    "\r\n"
                ).toByteArray(Charsets.UTF_8)
            val group = InetAddress.getByName("239.255.255.250")
            socket.send(DatagramPacket(payload, payload.size, group, 1900))
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + 2500L
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val location = ssdpHeader(text, "LOCATION") ?: continue
                out.add(location)
            }
        } catch (_: Exception) {
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
        return out
    }
}

internal fun ssdpHeader(message: String, name: String): String? {
    for (line in message.lineSequence()) {
        val idx = line.indexOf(':')
        if (idx <= 0) continue
        if (line.substring(0, idx).trim().equals(name, ignoreCase = true)) {
            return line.substring(idx + 1).trim()
        }
    }
    return null
}

internal fun parseDlnaDescription(xml: String, location: String): DetectedDlna? {
    val deviceType = dlnaXmlTag(xml, "deviceType").orEmpty()
    val renderer = deviceType.contains("MediaRenderer", ignoreCase = true) ||
        xml.contains("AVTransport", ignoreCase = true)
    if (!renderer) return null
    val service = avTransportService(xml) ?: return null
    if (!dlnaKeepRenderer(true)) return null
    val control = dlnaResolveUrl(location, service)
    val parsed = dlnaParseUrl(control) ?: return null
    val name = dlnaXmlTag(xml, "friendlyName")?.ifEmpty { null } ?: parsed.host
    return DetectedDlna(id = control, name = name, controlUrl = control, host = parsed.host)
}

internal fun avTransportService(xml: String): String? {
    val blocks = Regex(
        "<service(?:\\s[^>]*)?>[\\s\\S]*?</service>",
        RegexOption.IGNORE_CASE,
    ).findAll(xml)
    for (block in blocks) {
        val text = block.value
        val type = dlnaXmlTag(text, "serviceType").orEmpty()
        if (!type.contains("AVTransport", ignoreCase = true)) continue
        val control = dlnaXmlTag(text, "controlURL") ?: continue
        if (control.isNotEmpty()) return control
    }
    return null
}

private fun fetchRenderer(location: String): DetectedDlna? {
    val url = dlnaParseUrl(location) ?: return null
    val reply = try {
        dlnaSocketHttp(url.host, url.port, "GET", url.path)
    } catch (_: Exception) {
        return null
    }
    if (reply.status !in 200..299) return null
    return parseDlnaDescription(reply.body, location)
}
