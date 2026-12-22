package com.davidlang.cameracast

internal const val CAST_SETUP_HTTPS_PORT = 8443
internal const val CAST_SETUP_HTTP_PORT = 8008
internal const val CAST_HOTSPOT_ADDRESS = "192.168.255.249"

internal data class CastHttpsProbe(
    val unreachable: Boolean,
    val statuses: List<Int> = emptyList(),
)

internal data class CastDeviceInfo(
    val name: String,
    val model: String,
    val firmware: String,
)

internal data class CastScanNetwork(
    val ssid: String,
    val signal: Int,
    val secured: Boolean,
    val wpaAuth: Int = 1,
    val wpaCipher: Int = 1,
)

internal data class CastJoinState(
    val name: String,
    val connected: Boolean,
    val ssid: String,
    val ipAddress: String,
    val setupState: Int,
    val publicKey: String,
)

internal data class CastSavedNetwork(
    val ssid: String,
    val wpaId: Int,
)

/** 8443 when it answers the setup endpoints; 8008 when 8443 is unreachable or returns 403. */
internal fun chooseCastSetupPort(probe: CastHttpsProbe): Int {
    if (probe.unreachable) return CAST_SETUP_HTTP_PORT
    if (probe.statuses.any { it == 403 }) return CAST_SETUP_HTTP_PORT
    if (probe.statuses.isEmpty()) return CAST_SETUP_HTTP_PORT
    return CAST_SETUP_HTTPS_PORT
}

internal fun chromecastAddressFromLink(shown: String?): String {
    val candidate = shown?.trim().orEmpty()
    if (candidate.isNotEmpty() && candidate != "0.0.0.0" && looksLikeIpv4(candidate)) {
        return candidate
    }
    return CAST_HOTSPOT_ADDRESS
}

/** Joined-link gateway, or the default hotspot address. A previous network's DHCP server is not used. */
internal fun chromecastAddressOnJoinedLink(
    joinedLinkGateway: String?,
    @Suppress("UNUSED_PARAMETER") previousNetworkDhcpServer: String?,
): String {
    return chromecastAddressFromLink(joinedLinkGateway)
}

internal fun hotspotScanStillCurrent(scanGeneration: Int, currentGeneration: Int): Boolean {
    return scanGeneration == currentGeneration
}

/** A destroyed or finishing setup screen leaves the hotspot join for the screen that replaced it. */
internal fun failedCastReadReleasesHotspot(hotspotPath: Boolean, screenStillOpen: Boolean): Boolean {
    return hotspotPath && screenStillOpen
}

internal fun looksLikeIpv4(value: String): Boolean {
    val parts = value.split('.')
    if (parts.size != 4) return false
    return parts.all { part ->
        val n = part.toIntOrNull() ?: return false
        n in 0..255 && part == n.toString()
    }
}

internal fun parseEurekaInfo(json: String): CastDeviceInfo {
    val root = parseJson(json) as? Map<*, *> ?: return CastDeviceInfo("", "", "")
    val name = jsonString(root["name"])
    val firmware = jsonString(root["cast_build_revision"]).ifEmpty { jsonString(root["build_version"]) }
    val nested = root["device_info"] as? Map<*, *>
    val model = jsonString(root["model_name"])
        .ifEmpty { jsonString(nested?.get("model_name")) }
        .ifEmpty { jsonString(root["model"]) }
    return CastDeviceInfo(name, model, firmware)
}

internal fun parseScanResults(json: String): List<CastScanNetwork> {
    val rows = jsonArray(parseJson(json))
    val out = ArrayList<CastScanNetwork>()
    for (row in rows) {
        val obj = row as? Map<*, *> ?: continue
        val ssid = jsonString(obj["ssid"])
        if (ssid.isEmpty()) continue
        val signal = jsonInt(obj["signal_level"]) ?: jsonInt(obj["rssi"]) ?: 0
        val auth = jsonInt(obj["wpa_auth"])
        val cipher = jsonInt(obj["wpa_cipher"])
        val secured = if (auth != null) auth != 1 else jsonString(obj["wpa_auth"]).isNotEmpty()
        val wpaAuth = auth ?: if (secured) 7 else 1
        val wpaCipher = cipher ?: if (secured) 4 else 1
        out.add(CastScanNetwork(ssid, signal, secured, wpaAuth, wpaCipher))
    }
    return out
}

internal fun parseCastJoinState(json: String): CastJoinState {
    val root = parseJson(json) as? Map<*, *> ?: return CastJoinState("", false, "", "", 0, "")
    val wifi = root["wifi"] as? Map<*, *>
    val name = jsonString(root["name"])
    val connected = jsonBool(root["connected"])
    val ssid = jsonString(root["ssid"]).ifEmpty { jsonString(wifi?.get("ssid")) }
    val ip = jsonString(root["ip_address"]).ifEmpty { jsonString(wifi?.get("ip_address")) }
    val setupState = jsonInt(root["setup_state"]) ?: 0
    val publicKey = jsonString(root["public_key"])
    return CastJoinState(name, connected, ssid, ip, setupState, publicKey)
}

internal fun parseConfiguredNetworks(json: String): List<CastSavedNetwork> {
    val rows = jsonArray(parseJson(json))
    val out = ArrayList<CastSavedNetwork>()
    for (row in rows) {
        val obj = row as? Map<*, *> ?: continue
        val ssid = jsonString(obj["ssid"])
        if (ssid.isEmpty()) continue
        out.add(CastSavedNetwork(ssid, jsonInt(obj["wpa_id"]) ?: 0))
    }
    return out
}

internal fun parseJson(text: String): Any? = JsonReader(text).parseValue()

private fun jsonArray(value: Any?): List<*> = when (value) {
    is List<*> -> value
    is Map<*, *> -> (value["networks"] as? List<*>) ?: (value["results"] as? List<*>) ?: emptyList<Any>()
    else -> emptyList<Any>()
}

private fun jsonString(value: Any?): String = when (value) {
    is String -> value
    is Number -> value.toString()
    else -> ""
}

private fun jsonInt(value: Any?): Int? = when (value) {
    is Int -> value
    is Long -> value.toInt()
    is Double -> value.toInt()
    is String -> value.toIntOrNull()
    else -> null
}

private fun jsonBool(value: Any?): Boolean = when (value) {
    is Boolean -> value
    is String -> value.equals("true", ignoreCase = true)
    is Number -> value.toInt() != 0
    else -> false
}

private class JsonReader(private val text: String) {
    private var i = 0

    fun parseValue(): Any? {
        skip()
        if (i >= text.length) return null
        return when (text[i]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            else -> parseNumber()
        }
    }

    private fun parseObject(): Map<String, Any?> {
        i++
        val out = LinkedHashMap<String, Any?>()
        skip()
        if (peek('}')) {
            i++
            return out
        }
        while (i < text.length) {
            skip()
            val key = parseString()
            skip()
            if (peek(':')) i++
            out[key] = parseValue()
            skip()
            if (peek(',')) {
                i++
                continue
            }
            if (peek('}')) {
                i++
                break
            }
            break
        }
        return out
    }

    private fun parseArray(): List<Any?> {
        i++
        val out = ArrayList<Any?>()
        skip()
        if (peek(']')) {
            i++
            return out
        }
        while (i < text.length) {
            out.add(parseValue())
            skip()
            if (peek(',')) {
                i++
                continue
            }
            if (peek(']')) {
                i++
                break
            }
            break
        }
        return out
    }

    private fun parseString(): String {
        if (!peek('"')) return ""
        i++
        val out = StringBuilder()
        while (i < text.length) {
            val c = text[i++]
            if (c == '"') break
            if (c != '\\' || i >= text.length) {
                out.append(c)
                continue
            }
            when (val esc = text[i++]) {
                '"', '\\', '/' -> out.append(esc)
                'b' -> out.append('\b')
                'f' -> out.append('\u000c')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'u' -> {
                    if (i + 4 <= text.length) {
                        out.append(text.substring(i, i + 4).toInt(16).toChar())
                        i += 4
                    }
                }
                else -> out.append(esc)
            }
        }
        return out.toString()
    }

    private fun parseNumber(): Number {
        val start = i
        if (peek('-')) i++
        while (i < text.length && (text[i].isDigit() || text[i] == '.' || text[i] == 'e' || text[i] == 'E' || text[i] == '+' || text[i] == '-')) {
            i++
        }
        val raw = text.substring(start, i)
        return raw.toIntOrNull() ?: raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: 0
    }

    private fun parseLiteral(word: String, value: Any?): Any? {
        if (text.startsWith(word, i)) {
            i += word.length
            return value
        }
        return null
    }

    private fun skip() {
        while (i < text.length && text[i].isWhitespace()) i++
    }

    private fun peek(c: Char): Boolean = i < text.length && text[i] == c
}
