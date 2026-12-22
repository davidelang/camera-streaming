package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher

class CastWifiTest {
    @Test
    fun passwordEncryptsToKnownPkcs1PublicKey() {
        val pair = rsaPair()
        val publicKey = pair.public as RSAPublicKey
        val privateKey = pair.private as RSAPrivateKey
        val pkcs1 = castBase64Encode(pkcs1Der(publicKey.modulus, publicKey.publicExponent))
        val placeholder = "placeholder-not-a-real-password"
        val encrypted = encryptCastWifiPassword(placeholder, pkcs1)
        assertTrue(encrypted.isNotEmpty())
        assertFalse(encrypted.contains(placeholder))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, privateKey)
        val plain = String(cipher.doFinal(castBase64Decode(encrypted)), Charsets.UTF_8)
        assertEquals(placeholder, plain)
    }

    @Test
    fun wpaAuthAndCipherComeFromScanIncludingOpen() {
        val scanned = parseScanResults(
            """
            [
              {"ssid":"DDJP5","wpa_auth":7,"wpa_cipher":4,"signal_level":-42},
              {"ssid":"cafe","wpa_auth":1,"wpa_cipher":1,"signal_level":-60}
            ]
            """.trimIndent(),
        )
        val secured = scanChoiceForSsid(scanned, "DDJP5")
        val open = scanChoiceForSsid(scanned, "cafe")
        assertNotNull(secured)
        assertNotNull(open)
        assertEquals(7, secured!!.wpaAuth)
        assertEquals(4, secured.wpaCipher)
        assertTrue(secured.secured)
        assertEquals(1, open!!.wpaAuth)
        assertEquals(1, open.wpaCipher)
        assertFalse(open.secured)
    }

    @Test
    fun securedConnectWifiAlwaysContainsEncPasswd() {
        assertNull(buildConnectWifiBody("DDJP5", 7, 4, null))
        assertNull(buildConnectWifiBody("DDJP5", 7, 4, ""))
        val body = buildConnectWifiBody("DDJP5", 7, 4, "encrypted-value")
        assertNotNull(body)
        assertTrue(body!!.contains("\"enc_passwd\""))
        assertTrue(body.contains("encrypted-value"))
        val open = buildConnectWifiBody("cafe", 1, 1, null)
        assertNotNull(open)
        assertFalse(open!!.contains("enc_passwd"))
    }

    @Test
    fun forgetOnlyNewFailedSsidAgainstPreAttemptList() {
        val before = listOf(CastSavedNetwork("dlang-phone2", 0))
        assertTrue(shouldForgetFailedJoin(true, "DDJP5", before))
        assertFalse(shouldForgetFailedJoin(true, "dlang-phone2", before))
        assertFalse(shouldForgetFailedJoin(false, "DDJP5", before))
        assertFalse(shouldForgetFailedJoin(true, "DDJP5", null))
    }

    @Test
    fun lostLanConnectionIsToldApartFromRefusedRequest() {
        assertEquals(CastRequestFate.LostConnection, lanRequestFate(0, lostConnection = true))
        assertEquals(CastRequestFate.LostConnection, lanRequestFate(0, lostConnection = false))
        assertEquals(CastRequestFate.Refused, lanRequestFate(500, lostConnection = false))
        assertEquals(CastRequestFate.Answered, lanRequestFate(200, lostConnection = false))
    }

    @Test
    fun setupSsidWatchNeedsScanPermissionBeforeSuccessConfirm() {
        assertFalse(canWatchSetupSsid(false))
        assertTrue(canWatchSetupSsid(true))
        val skipped = setupSsidWatchResult(hasScanPermission = false, foundSsid = null)
        assertFalse(skipped.watched)
        assertFalse(lanJoinMayOfferSuccessConfirm(skipped))
        val absent = setupSsidWatchResult(hasScanPermission = true, foundSsid = null)
        assertTrue(absent.watched)
        assertTrue(lanJoinMayOfferSuccessConfirm(absent))
        val found = setupSsidWatchResult(hasScanPermission = true, foundSsid = "Chromecast.m,")
        assertEquals("Chromecast.m,", found.ssid)
        assertFalse(lanJoinMayOfferSuccessConfirm(found))
    }

    @Test
    fun saveWifiCountsOnlyWhenTheChromecastAcknowledges() {
        assertTrue(saveWifiAcknowledged(200))
        assertTrue(saveWifiAcknowledged(204))
        assertFalse(saveWifiAcknowledged(0))
        assertFalse(saveWifiAcknowledged(500))
    }

    @Test
    fun setupSsidIsTheDeviceName() {
        assertTrue(setupSsidMatchesDevice("dlang", "dlang"))
        assertEquals("dlang", findSetupSsid(listOf("home", "dlang"), "dlang"))
    }

    @Test
    fun setupSsidIsTheDeviceNamePlusUltraSuffix() {
        assertTrue(setupSsidMatchesDevice("dlang.m,", "dlang"))
        assertEquals("dlang.m,", findSetupSsid(listOf("home", "dlang.m,"), "dlang"))
    }

    @Test
    fun homeSsidThatOnlyStartsWithTheNameIsNotTheSetupNetwork() {
        assertFalse(setupSsidMatchesDevice("dlang-phone2", "dlang"))
        assertNull(findSetupSsid(listOf("dlang-phone2", "home"), "dlang"))
    }

    @Test
    fun lanConfirmationRejectsADifferentChromecastOnTheTargetSsid() {
        val other = CastJoinState("other-cast", true, "DDJP5", "192.168.1.50", 0, "")
        assertFalse(
            lanJoinConfirmed(
                other,
                "DDJP5",
                expectedName = "Living Room",
                reachedAddress = "192.168.1.50",
                expectedAddress = "192.168.1.20",
            ),
        )
        val ours = CastJoinState("Living Room", true, "DDJP5", "192.168.1.40", 0, "")
        assertTrue(
            lanJoinConfirmed(
                ours,
                "DDJP5",
                expectedName = "Living Room",
                reachedAddress = "192.168.1.40",
                expectedAddress = "192.168.1.20",
            ),
        )
        assertFalse(
            lanDeviceMatchesSetup(
                deviceName = "other-cast",
                deviceAddress = "192.168.1.50",
                expectedName = "Living Room",
                expectedAddress = "192.168.1.20",
            ),
        )
        assertTrue(
            lanDeviceMatchesSetup(
                deviceName = "Living Room",
                deviceAddress = "192.168.1.40",
                expectedName = "Living Room",
                expectedAddress = "192.168.1.20",
            ),
        )
    }

    @Test
    fun mixedLanSearchConfirmsOnlyTheDeviceBeingSetUp() {
        val setupName = "Living Room"
        val setupAddress = "192.168.1.20"
        val other = CastLanDevice("Kitchen", "Chromecast", setupAddress)
        val ours = CastLanDevice(setupName, "Chromecast", "192.168.1.40")
        val found = listOf(other, ours)
        val confirmed = ArrayList<CastLanDevice>()
        for (device in found) {
            if (!lanDeviceMatchesSetup(device.name, device.address, setupName, setupAddress)) continue
            val state = if (device.address == ours.address) {
                CastJoinState(setupName, true, "DDJP5", device.address, 0, "")
            } else {
                CastJoinState(other.name, true, "DDJP5", device.address, 0, "")
            }
            if (lanJoinConfirmed(state, "DDJP5", setupName, device.address, setupAddress)) {
                confirmed.add(device)
            }
        }
        assertEquals(2, found.size)
        assertEquals(setupAddress, found[0].address)
        assertEquals(1, confirmed.size)
        assertEquals(ours.address, confirmed[0].address)
        assertEquals(setupName, confirmed[0].name)
        assertFalse(
            lanJoinConfirmed(
                CastJoinState(other.name, true, "DDJP5", other.address, 0, ""),
                "DDJP5",
                expectedName = setupName,
                reachedAddress = other.address,
                expectedAddress = setupAddress,
            ),
        )
    }

    private fun rsaPair() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun pkcs1Der(modulus: BigInteger, exponent: BigInteger): ByteArray {
        val mod = derInteger(modulus)
        val exp = derInteger(exponent)
        return derSequence(mod + exp)
    }

    private fun derInteger(value: BigInteger): ByteArray {
        var bytes = value.toByteArray()
        if (bytes[0] < 0) {
            bytes = byteArrayOf(0) + bytes
        }
        return byteArrayOf(0x02) + derLength(bytes.size) + bytes
    }

    private fun derSequence(body: ByteArray): ByteArray {
        return byteArrayOf(0x30) + derLength(body.size) + body
    }

    private fun derLength(size: Int): ByteArray {
        if (size < 0x80) return byteArrayOf(size.toByte())
        if (size < 0x100) return byteArrayOf(0x81.toByte(), size.toByte())
        return byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
    }
}
