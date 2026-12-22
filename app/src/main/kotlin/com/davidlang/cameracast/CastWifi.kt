package com.davidlang.cameracast

import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

internal const val CAST_HOTSPOT_JOIN_WAIT_MS = 45_000L
internal const val CAST_LAN_SETUP_WATCH_MS = 90_000L
internal const val CAST_POLL_MS = 1_000L

internal enum class CastRequestFate {
    Answered,
    LostConnection,
    Refused,
}

internal data class CastScanChoice(
    val ssid: String,
    val wpaAuth: Int,
    val wpaCipher: Int,
    val secured: Boolean,
)

internal fun castWifiChangeWarns(remoteLive: Boolean, routeName: String, deviceName: String): Boolean {
    if (!remoteLive) return false
    if (routeName.isEmpty() || deviceName.isEmpty()) return false
    return routeName == deviceName ||
        routeName.contains(deviceName) ||
        deviceName.contains(routeName)
}

internal fun scanChoiceForSsid(scanned: List<CastScanNetwork>, ssid: String): CastScanChoice? {
    val row = scanned.firstOrNull { it.ssid == ssid } ?: return null
    return CastScanChoice(row.ssid, row.wpaAuth, row.wpaCipher, row.secured)
}

internal fun hiddenScanChoice(ssid: String, passwordEntered: Boolean): CastScanChoice {
    return if (passwordEntered) {
        CastScanChoice(ssid, 7, 4, secured = true)
    } else {
        CastScanChoice(ssid, 1, 1, secured = false)
    }
}

internal fun jsonQuote(value: String): String {
    val out = StringBuilder("\"")
    for (c in value) {
        when (c) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (c.code < 0x20) {
                out.append("\\u%04x".format(c.code))
            } else {
                out.append(c)
            }
        }
    }
    out.append('"')
    return out.toString()
}

/**
 * A secured body always carries enc_passwd. An open network sends no password.
 * Returns null when a secured request would be built without enc_passwd.
 */
internal fun buildConnectWifiBody(
    ssid: String,
    wpaAuth: Int,
    wpaCipher: Int,
    encPasswd: String?,
): String? {
    val secured = wpaAuth != 1
    if (secured && encPasswd.isNullOrEmpty()) return null
    val body = StringBuilder()
    body.append("{\"ssid\":").append(jsonQuote(ssid))
    body.append(",\"wpa_auth\":").append(wpaAuth)
    body.append(",\"wpa_cipher\":").append(wpaCipher)
    if (secured) {
        body.append(",\"enc_passwd\":").append(jsonQuote(encPasswd!!))
    }
    body.append('}')
    return body.toString()
}

internal fun saveWifiBody(): String = "{\"keep_hotspot_until_connected\":true}"

internal fun forgetWifiBody(wpaId: Int): String = "{\"wpa_id\":$wpaId}"

internal fun renameBody(name: String): String = "{\"name\":${jsonQuote(name)}}"

internal fun nameToSend(current: String, wanted: String): String? {
    val next = wanted.trim()
    if (next.isEmpty() || next == current) return null
    return next
}

internal fun encryptCastWifiPassword(password: String, publicKeyB64: String): String {
    val key = castRsaPublicKey(publicKeyB64)
    val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
    return castBase64Encode(encrypted)
}

internal fun castRsaPublicKey(publicKeyB64: String): PublicKey {
    val der = castBase64Decode(publicKeyB64.replace("\\s".toRegex(), ""))
    val factory = KeyFactory.getInstance("RSA")
    return try {
        factory.generatePublic(X509EncodedKeySpec(der))
    } catch (_: Exception) {
        factory.generatePublic(pkcs1ToRsaSpec(der))
    }
}

internal fun hotspotJoinSucceeded(state: CastJoinState, targetSsid: String): Boolean {
    return state.connected && state.ssid == targetSsid
}

internal fun hotspotJoinFailed(state: CastJoinState, targetSsid: String, elapsedMs: Long): Boolean {
    if (hotspotJoinSucceeded(state, targetSsid)) return false
    return elapsedMs >= CAST_HOTSPOT_JOIN_WAIT_MS
}

internal fun lanRequestFate(status: Int, lostConnection: Boolean): CastRequestFate {
    if (lostConnection || status == 0) return CastRequestFate.LostConnection
    if (status in 200..299) return CastRequestFate.Answered
    return CastRequestFate.Refused
}

internal fun shouldForgetFailedJoin(
    attemptFailed: Boolean,
    targetSsid: String,
    savedBefore: List<CastSavedNetwork>?,
): Boolean {
    if (!attemptFailed) return false
    if (savedBefore == null) return false
    return savedBefore.none { it.ssid == targetSsid }
}

internal fun savedWpaId(saved: List<CastSavedNetwork>, ssid: String): Int? {
    return saved.firstOrNull { it.ssid == ssid }?.wpaId
}

internal fun setupSsidMatchesDevice(ssid: String, deviceName: String): Boolean {
    if (ssid.isEmpty() || deviceName.isEmpty()) return false
    return ssid == deviceName || ssid == deviceName + ".m,"
}

internal fun findSetupSsid(nearby: List<String>, deviceName: String): String? {
    return nearby.firstOrNull { setupSsidMatchesDevice(it, deviceName) }
}

internal fun lanDeviceMatchesSetup(
    deviceName: String,
    deviceAddress: String,
    expectedName: String,
    expectedAddress: String,
): Boolean {
    if (expectedAddress.isNotEmpty() && deviceAddress == expectedAddress) return true
    if (expectedName.isNotEmpty() && deviceName == expectedName) return true
    return false
}

internal fun lanJoinConfirmed(
    state: CastJoinState,
    targetSsid: String,
    expectedName: String,
    reachedAddress: String,
    expectedAddress: String,
): Boolean {
    if (!state.connected || state.ssid != targetSsid) return false
    if (expectedName.isNotEmpty()) return state.name == expectedName
    return expectedAddress.isNotEmpty() && reachedAddress == expectedAddress
}

internal fun canWatchSetupSsid(hasScanPermission: Boolean): Boolean = hasScanPermission

internal fun saveWifiAcknowledged(status: Int): Boolean = status in 200..299

internal data class CastSetupSsidWatchResult(
    val watched: Boolean,
    val ssid: String?,
)

internal fun setupSsidWatchResult(hasScanPermission: Boolean, foundSsid: String?): CastSetupSsidWatchResult {
    if (!canWatchSetupSsid(hasScanPermission)) {
        return CastSetupSsidWatchResult(watched = false, ssid = null)
    }
    return CastSetupSsidWatchResult(watched = true, ssid = foundSsid)
}

internal fun lanJoinMayOfferSuccessConfirm(watch: CastSetupSsidWatchResult): Boolean {
    return watch.watched && watch.ssid == null
}

internal fun forgottenNetworkInUse(savedSsid: String, currentSsid: String): Boolean {
    return savedSsid.isNotEmpty() && savedSsid == currentSsid
}

private const val CAST_B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

internal fun castBase64Encode(data: ByteArray): String {
    val out = StringBuilder((data.size + 2) / 3 * 4)
    var i = 0
    while (i < data.size) {
        val b0 = data[i].toInt() and 0xff
        val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xff else 0
        val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xff else 0
        out.append(CAST_B64[b0 shr 2])
        out.append(CAST_B64[((b0 and 0x03) shl 4) or (b1 shr 4)])
        out.append(if (i + 1 < data.size) CAST_B64[((b1 and 0x0f) shl 2) or (b2 shr 6)] else '=')
        out.append(if (i + 2 < data.size) CAST_B64[b2 and 0x3f] else '=')
        i += 3
    }
    return out.toString()
}

internal fun castBase64Decode(text: String): ByteArray {
    val clean = text.filter { it != '\n' && it != '\r' && it != ' ' }
    val out = ArrayList<Byte>()
    var i = 0
    while (i < clean.length) {
        val c0 = b64Value(clean[i++])
        val c1 = if (i < clean.length) b64Value(clean[i++]) else 0
        val pad2 = i >= clean.length || clean[i] == '='
        val c2 = if (!pad2) b64Value(clean[i]) else 0
        if (!pad2) i++
        val pad3 = i >= clean.length || clean[i] == '='
        val c3 = if (!pad3) b64Value(clean[i]) else 0
        if (!pad3) i++
        out.add(((c0 shl 2) or (c1 shr 4)).toByte())
        if (!pad2) out.add((((c1 and 0x0f) shl 4) or (c2 shr 2)).toByte())
        if (!pad3) out.add((((c2 and 0x03) shl 6) or c3).toByte())
        if (pad2 || pad3) break
    }
    return out.toByteArray()
}

private fun b64Value(c: Char): Int {
    val at = CAST_B64.indexOf(c)
    if (at < 0) throw IllegalArgumentException("base64")
    return at
}

private fun pkcs1ToRsaSpec(pkcs1: ByteArray): RSAPublicKeySpec {
    val reader = DerReader(pkcs1)
    reader.expect(0x30)
    val modulus = reader.readInteger()
    val exponent = reader.readInteger()
    return RSAPublicKeySpec(modulus, exponent)
}

private class DerReader(private val data: ByteArray) {
    private var i = 0

    fun expect(tag: Int) {
        if (i >= data.size || data[i].toInt() and 0xff != tag) {
            throw IllegalArgumentException("der")
        }
        i++
        readLength()
    }

    fun readInteger(): BigInteger {
        if (i >= data.size || data[i].toInt() and 0xff != 0x02) {
            throw IllegalArgumentException("der")
        }
        i++
        val len = readLength()
        val start = i
        i += len
        return BigInteger(1, data.copyOfRange(start, start + len))
    }

    private fun readLength(): Int {
        if (i >= data.size) throw IllegalArgumentException("der")
        val first = data[i++].toInt() and 0xff
        if (first < 0x80) return first
        val count = first and 0x7f
        var len = 0
        repeat(count) {
            if (i >= data.size) throw IllegalArgumentException("der")
            len = (len shl 8) or (data[i++].toInt() and 0xff)
        }
        return len
    }
}
