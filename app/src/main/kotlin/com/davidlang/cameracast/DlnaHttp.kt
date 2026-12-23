package com.davidlang.cameracast

import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

internal data class DlnaHttpReply(
    val status: Int,
    val body: String,
)

internal data class DlnaUrl(
    val host: String,
    val port: Int,
    val path: String,
)

/** Cleartext HTTP as a socket to one host. */
internal fun dlnaSocketHttp(
    host: String,
    port: Int,
    method: String,
    path: String,
    body: String? = null,
    headers: Map<String, String> = emptyMap(),
    timeoutMs: Int = 8000,
): DlnaHttpReply {
    val socket = Socket()
    socket.soTimeout = timeoutMs
    socket.connect(InetSocketAddress(host, port), 4000)
    val payload = body ?: ""
    val request = StringBuilder()
    request.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
    request.append("Host: ").append(host).append(':').append(port).append("\r\n")
    request.append("Connection: close\r\n")
    for ((key, value) in headers) {
        request.append(key).append(": ").append(value).append("\r\n")
    }
    if (body != null) {
        request.append("Content-Length: ").append(payload.toByteArray(Charsets.UTF_8).size).append("\r\n")
    }
    request.append("\r\n")
    request.append(payload)
    socket.getOutputStream().write(request.toString().toByteArray(Charsets.UTF_8))
    socket.getOutputStream().flush()
    val raw = dlnaReadAll(socket.getInputStream())
    socket.close()
    return dlnaParseHttpReply(raw)
}

internal fun dlnaParseUrl(raw: String): DlnaUrl? {
    return try {
        val uri = URI(raw)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 80
        val path = buildString {
            append(if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath)
            if (!uri.rawQuery.isNullOrEmpty()) append('?').append(uri.rawQuery)
        }
        DlnaUrl(host, port, path)
    } catch (_: Exception) {
        null
    }
}

internal fun dlnaResolveUrl(base: String, maybeRelative: String): String {
    val trimmed = maybeRelative.trim()
    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
    return try {
        URI(base).resolve(trimmed).toString()
    } catch (_: Exception) {
        trimmed
    }
}

internal fun dlnaParseHttpReply(raw: String): DlnaHttpReply {
    val split = raw.indexOf("\r\n\r\n")
    val header = if (split >= 0) raw.substring(0, split) else raw
    val body = if (split >= 0) raw.substring(split + 4) else ""
    val statusLine = header.lineSequence().firstOrNull().orEmpty()
    val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
    val decoded = if (header.contains("Transfer-Encoding: chunked", ignoreCase = true)) {
        dlnaDecodeChunked(body)
    } else {
        body
    }
    return DlnaHttpReply(status, decoded)
}

private fun dlnaDecodeChunked(body: String): String {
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

private fun dlnaReadAll(stream: java.io.InputStream): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(4096)
    while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toString(Charsets.UTF_8.name())
}

internal fun dlnaXmlEscape(text: String): String =
    text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

internal fun dlnaXmlTag(xml: String, tag: String): String? {
    val open = Regex("<$tag(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
    val close = Regex("</$tag>", RegexOption.IGNORE_CASE)
    val start = open.find(xml) ?: return null
    val from = start.range.last + 1
    val end = close.find(xml, from) ?: return null
    return xml.substring(from, end.range.first).trim()
}
