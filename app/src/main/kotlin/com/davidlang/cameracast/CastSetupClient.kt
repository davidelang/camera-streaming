package com.davidlang.cameracast

import android.net.Network
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

internal data class CastHttpReply(
    val status: Int,
    val body: String,
)

internal data class CastSetupSnapshot(
    val port: Int,
    val info: CastDeviceInfo,
    val scanned: List<CastScanNetwork>,
    val saved: List<CastSavedNetwork>,
    val join: CastJoinState,
)

/**
 * Talks to one Chromecast. HTTPS 8443 is tried first. HTTP 8008 is a socket
 * to that host only after 8443 failed. The Chromecast certificate is accepted
 * only on this HTTPS connection.
 */
internal class CastSetupClient(
    private val host: String,
    private val network: Network?,
) {
    var port: Int = CAST_SETUP_HTTPS_PORT
        private set
    private var cleartext = false
    private var portReady = false

    fun load(): CastSetupSnapshot {
        val probe = probeHttps()
        port = chooseCastSetupPort(probe)
        cleartext = port == CAST_SETUP_HTTP_PORT
        portReady = true
        return readSnapshot()
    }

    private fun readSnapshot(): CastSetupSnapshot {
        var info = get("/setup/eureka_info")
        if (info.status == 403 && !cleartext) {
            port = CAST_SETUP_HTTP_PORT
            cleartext = true
            info = get("/setup/eureka_info")
        }
        post("/setup/scan_wifi")
        try {
            Thread.sleep(1500)
        } catch (_: InterruptedException) {
        }
        var scan = get("/setup/scan_results")
        var saved = get("/setup/configured_networks")
        if (!cleartext && (scan.status == 403 || saved.status == 403)) {
            port = CAST_SETUP_HTTP_PORT
            cleartext = true
            scan = get("/setup/scan_results")
            saved = get("/setup/configured_networks")
        }
        return CastSetupSnapshot(
            port = port,
            info = parseEurekaInfo(info.body),
            scanned = if (scan.status in 200..299) parseScanResults(scan.body) else emptyList(),
            saved = if (saved.status in 200..299) parseConfiguredNetworks(saved.body) else emptyList(),
            join = parseCastJoinState(info.body),
        )
    }

    fun ensurePort() {
        if (portReady) return
        val probe = probeHttps()
        port = chooseCastSetupPort(probe)
        cleartext = port == CAST_SETUP_HTTP_PORT
        portReady = true
    }

    fun readJoinState(): CastJoinState? {
        ensurePort()
        val info = getAllowFail("/setup/eureka_info")
        if (info.status !in 200..299) return null
        return parseCastJoinState(info.body)
    }

    fun readConfiguredNetworks(): List<CastSavedNetwork>? {
        ensurePort()
        val saved = getAllowFail("/setup/configured_networks")
        if (saved.status !in 200..299) return null
        return parseConfiguredNetworks(saved.body)
    }

    fun rescan(): List<CastScanNetwork> {
        ensurePort()
        postJson("/setup/scan_wifi", "")
        try {
            Thread.sleep(1500)
        } catch (_: InterruptedException) {
        }
        val scan = getAllowFail("/setup/scan_results")
        return if (scan.status in 200..299) parseScanResults(scan.body) else emptyList()
    }

    fun connectWifi(body: String): CastHttpReply = postJson("/setup/connect_wifi", body, writeTimeout = true)

    /** LAN join: return quickly so save_wifi can still go to the old address. */
    fun connectWifiLan(body: String): CastHttpReply =
        postJson("/setup/connect_wifi", body, writeTimeout = true, readTimeoutMs = 3000)

    fun saveWifi(): CastHttpReply = postJson("/setup/save_wifi", saveWifiBody(), writeTimeout = true)

    fun forgetWifi(wpaId: Int): CastHttpReply = postJson("/setup/forget_wifi", forgetWifiBody(wpaId), writeTimeout = true)

    fun setName(name: String): CastHttpReply = postJson("/setup/set_eureka_info", renameBody(name), writeTimeout = true)

    private fun probeHttps(): CastHttpsProbe {
        val statuses = ArrayList<Int>()
        val info = try {
            https("GET", "/setup/eureka_info", null)
        } catch (_: Exception) {
            return CastHttpsProbe(unreachable = true)
        }
        statuses.add(info.status)
        if (info.status != 403) {
            statuses.add(statusOrSkip("/setup/configured_networks"))
            statuses.add(statusOrSkip("/setup/scan_results"))
        }
        return CastHttpsProbe(unreachable = false, statuses = statuses)
    }

    private fun statusOrSkip(path: String): Int {
        return try {
            https("GET", path, null).status
        } catch (_: Exception) {
            0
        }
    }

    private fun get(path: String): CastHttpReply {
        return if (cleartext) socketHttp("GET", path, null) else https("GET", path, null)
    }

    private fun getAllowFail(path: String): CastHttpReply {
        return try {
            get(path)
        } catch (_: Exception) {
            CastHttpReply(0, "")
        }
    }

    private fun post(path: String): CastHttpReply {
        return postJson(path, "")
    }

    private fun postJson(
        path: String,
        body: String,
        writeTimeout: Boolean = false,
        readTimeoutMs: Int? = null,
    ): CastHttpReply {
        return try {
            if (cleartext) {
                socketHttp("POST", path, body, writeTimeout, readTimeoutMs)
            } else {
                https("POST", path, body, writeTimeout, readTimeoutMs)
            }
        } catch (_: Exception) {
            CastHttpReply(0, "")
        }
    }

    private fun https(
        method: String,
        path: String,
        body: String?,
        writeTimeout: Boolean = false,
        readTimeoutMs: Int? = null,
    ): CastHttpReply {
        val url = URL("https://$host:$CAST_SETUP_HTTPS_PORT$path")
        val raw = if (network != null) network.openConnection(url) else url.openConnection()
        val conn = raw as HttpsURLConnection
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf(ChromecastTrust), SecureRandom())
        conn.sslSocketFactory = ssl.socketFactory
        conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
        conn.connectTimeout = 4000
        conn.readTimeout = readTimeoutMs ?: if (writeTimeout) 15000 else 8000
        conn.requestMethod = method
        conn.instanceFollowRedirects = false
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val status = conn.responseCode
        val stream = if (status in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { readAll(it) } ?: ""
        conn.disconnect()
        return CastHttpReply(status, text)
    }

    private fun socketHttp(
        method: String,
        path: String,
        body: String?,
        writeTimeout: Boolean = false,
        readTimeoutMs: Int? = null,
    ): CastHttpReply {
        val socket = if (network != null) network.socketFactory.createSocket() else Socket()
        socket.soTimeout = readTimeoutMs ?: if (writeTimeout) 15000 else 8000
        socket.connect(InetSocketAddress(host, CAST_SETUP_HTTP_PORT), 4000)
        val payload = body ?: ""
        val request = StringBuilder()
        request.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
        request.append("Host: ").append(host).append(':').append(CAST_SETUP_HTTP_PORT).append("\r\n")
        request.append("Connection: close\r\n")
        if (body != null) {
            request.append("Content-Type: application/json\r\n")
            request.append("Content-Length: ").append(payload.toByteArray(Charsets.UTF_8).size).append("\r\n")
        }
        request.append("\r\n")
        request.append(payload)
        socket.getOutputStream().write(request.toString().toByteArray(Charsets.UTF_8))
        socket.getOutputStream().flush()
        val raw = readAll(socket.getInputStream())
        socket.close()
        return parseHttpReply(raw)
    }

    private object ChromecastTrust : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

internal fun parseHttpReply(raw: String): CastHttpReply {
    val split = raw.indexOf("\r\n\r\n")
    val header = if (split >= 0) raw.substring(0, split) else raw
    val body = if (split >= 0) raw.substring(split + 4) else ""
    val statusLine = header.lineSequence().firstOrNull().orEmpty()
    val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
    val decoded = if (header.contains("Transfer-Encoding: chunked", ignoreCase = true)) {
        decodeChunked(body)
    } else {
        body
    }
    return CastHttpReply(status, decoded)
}

private fun decodeChunked(body: String): String {
    val out = StringBuilder()
    var rest = body
    while (rest.isNotEmpty()) {
        val lineEnd = rest.indexOf("\r\n")
        if (lineEnd < 0) break
        val size = rest.substring(0, lineEnd).trim().toIntOrNull(16) ?: break
        if (size == 0) break
        val start = lineEnd + 2
        val end = (start + size).coerceAtMost(rest.length)
        out.append(rest.substring(start, end))
        rest = if (end + 2 <= rest.length) rest.substring(end + 2) else ""
    }
    return out.toString()
}

private fun readAll(stream: InputStream): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(4096)
    while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toString(Charsets.UTF_8.name())
}
