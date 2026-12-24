package com.davidlang.cameracast

import android.content.Context
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class DetectedDlna(
    val id: String,
    val name: String,
    val controlUrl: String,
    val host: String,
)

/** One missed SSDP round keeps the renderer; a second consecutive miss drops it. */
internal const val DLNA_RENDERER_MISS_LIMIT = 2

/** Discovers UPnP MediaRenderer devices that expose AVTransport and can play video. */
class DlnaFinder(context: Context) {
    private val app = context.applicationContext
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val lock = wifi.createMulticastLock("cameracast-dlna").apply { setReferenceCounted(false) }
    private val main = Handler(Looper.getMainLooper())
    private var io: ExecutorService? = Executors.newSingleThreadExecutor()
    private val found = LinkedHashMap<String, DetectedDlna>()
    private val misses = HashMap<String, Int>()
    @Volatile var renderers: List<DetectedDlna> = emptyList()
        private set
    @Volatile private var running = false
    private var onUpdate: ((List<DetectedDlna>) -> Unit)? = null
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            io?.execute { searchOnce() }
            main.postDelayed(this, 4_000L)
        }
    }

    fun start(onUpdate: (List<DetectedDlna>) -> Unit) {
        stop()
        io = Executors.newSingleThreadExecutor()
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
        try {
            io?.shutdownNow()
        } catch (_: Exception) {
        }
        io = null
    }

    private fun searchOnce() {
        if (!running) return
        val network = dlnaWifiNetwork(app)
        val locations = LinkedHashSet<String>()
        locations.addAll(ssdpSearch("urn:schemas-upnp-org:device:MediaRenderer:1", network))
        locations.addAll(ssdpSearch("urn:schemas-upnp-org:service:AVTransport:1", network))
        val next = LinkedHashMap<String, DetectedDlna>()
        for (location in locations) {
            val renderer = fetchRenderer(location, network) ?: continue
            next[renderer.id] = renderer
        }
        synchronized(found) {
            val merged = dlnaMergeSearchRound(found, misses, next)
            found.clear()
            found.putAll(merged.first)
            misses.clear()
            misses.putAll(merged.second)
            renderers = found.values.toList()
        }
        val snapshot = renderers
        val callback = onUpdate
        if (callback != null) main.post { callback(snapshot) }
    }

    private fun ssdpSearch(st: String, network: Network?): List<String> {
        val out = ArrayList<String>()
        var socket: DatagramSocket? = null
        try {
            if (network == null) return out
            socket = DatagramSocket(null)
            try {
                network.bindSocket(socket)
            } catch (_: Exception) {
                return out
            }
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
    val xmlVideo = dlnaXmlPlaysVideo(xml)
    if (xmlVideo == false) return null
    if (!dlnaKeepRenderer(xmlVideo != false)) return null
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

internal fun connectionManagerService(xml: String): String? {
    val blocks = Regex(
        "<service(?:\\s[^>]*)?>[\\s\\S]*?</service>",
        RegexOption.IGNORE_CASE,
    ).findAll(xml)
    for (block in blocks) {
        val text = block.value
        val type = dlnaXmlTag(text, "serviceType").orEmpty()
        if (!type.contains("ConnectionManager", ignoreCase = true)) continue
        val control = dlnaXmlTag(text, "controlURL") ?: continue
        if (control.isNotEmpty()) return control
    }
    return null
}

/** True when video is named, false when only audio is named, null when the XML is silent. */
internal fun dlnaXmlPlaysVideo(xml: String): Boolean? {
    val lower = xml.lowercase()
    val video = Regex("""video/[a-z0-9.+*-]+""").containsMatchIn(lower) ||
        lower.contains("object.item.videoitem")
    val audio = Regex("""audio/[a-z0-9.+*-]+""").containsMatchIn(lower)
    if (video) return true
    if (audio) return false
    return null
}

internal fun dlnaSinkPlaysVideo(sink: String): Boolean? {
    return dlnaXmlPlaysVideo(sink)
}

internal fun dlnaMergeSearchRound(
    held: Map<String, DetectedDlna>,
    misses: Map<String, Int>,
    round: Map<String, DetectedDlna>,
): Pair<LinkedHashMap<String, DetectedDlna>, HashMap<String, Int>> {
    val next = LinkedHashMap<String, DetectedDlna>()
    val nextMisses = HashMap<String, Int>()
    for ((id, renderer) in round) {
        next[id] = renderer
        nextMisses[id] = 0
    }
    for ((id, renderer) in held) {
        if (id in next) continue
        val miss = (misses[id] ?: 0) + 1
        if (miss < DLNA_RENDERER_MISS_LIMIT) {
            next[id] = renderer
            nextMisses[id] = miss
        }
    }
    return next to nextMisses
}

private fun fetchRenderer(location: String, network: Network?): DetectedDlna? {
    if (network == null) return null
    val url = dlnaParseUrl(location) ?: return null
    val reply = try {
        dlnaSocketHttp(url.host, url.port, "GET", url.path, network = network)
    } catch (_: Exception) {
        return null
    }
    if (reply.status !in 200..299) return null
    val parsed = parseDlnaDescription(reply.body, location) ?: return null
    val xmlVideo = dlnaXmlPlaysVideo(reply.body)
    val sinkVideo = if (xmlVideo == null) {
        connectionManagerPlaysVideo(reply.body, location, network)
    } else {
        null
    }
    if (!dlnaKeepRenderer(dlnaConfirmedVideo(xmlVideo, sinkVideo))) return null
    return parsed
}

private fun connectionManagerPlaysVideo(
    xml: String,
    location: String,
    network: Network?,
): Boolean? {
    val control = connectionManagerService(xml) ?: return null
    val resolved = dlnaResolveUrl(location, control)
    val url = dlnaParseUrl(resolved) ?: return null
    val envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
        "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
        "<s:Body>" +
        "<u:GetProtocolInfo xmlns:u=\"urn:schemas-upnp-org:service:ConnectionManager:1\">" +
        "</u:GetProtocolInfo>" +
        "</s:Body></s:Envelope>"
    val reply = try {
        dlnaSocketHttp(
            url.host,
            url.port,
            "POST",
            url.path,
            envelope,
            mapOf(
                "Content-Type" to "text/xml; charset=\"utf-8\"",
                "SOAPACTION" to "\"urn:schemas-upnp-org:service:ConnectionManager:1#GetProtocolInfo\"",
            ),
            network = network,
        )
    } catch (_: Exception) {
        return null
    }
    if (reply.status !in 200..299) return null
    val sink = dlnaXmlTag(reply.body, "Sink") ?: reply.body
    return dlnaSinkPlaysVideo(sink)
}
