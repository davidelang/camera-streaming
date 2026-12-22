package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastSetupTest {
    @Test
    fun https8443ChosenWhenItAnswers() {
        assertEquals(
            CAST_SETUP_HTTPS_PORT,
            chooseCastSetupPort(CastHttpsProbe(unreachable = false, statuses = listOf(200, 200, 200))),
        )
    }

    @Test
    fun http8008ChosenWhen8443Unreachable() {
        assertEquals(
            CAST_SETUP_HTTP_PORT,
            chooseCastSetupPort(CastHttpsProbe(unreachable = true)),
        )
    }

    @Test
    fun http8008ChosenWhen8443Returns403() {
        assertEquals(
            CAST_SETUP_HTTP_PORT,
            chooseCastSetupPort(CastHttpsProbe(unreachable = false, statuses = listOf(403))),
        )
        assertEquals(
            CAST_SETUP_HTTP_PORT,
            chooseCastSetupPort(CastHttpsProbe(unreachable = false, statuses = listOf(200, 403))),
        )
    }

    @Test
    fun configuredNetworksParsedForZeroOneAndSeveral() {
        assertTrue(parseConfiguredNetworks("[]").isEmpty())
        assertEquals(
            listOf(CastSavedNetwork("DDJP5", 0)),
            parseConfiguredNetworks("""[{"ssid":"DDJP5","wpa_auth":7,"wpa_cipher":4,"wpa_id":0}]"""),
        )
        assertEquals(
            listOf(
                CastSavedNetwork("dlang-5", 0),
                CastSavedNetwork("dlang", 1),
                CastSavedNetwork("DDJP2", 2),
                CastSavedNetwork("dlang-phone2", 3),
            ),
            parseConfiguredNetworks(
                """
                [
                  {"ssid":"dlang-5","wpa_auth":7,"wpa_cipher":4,"wpa_id":0},
                  {"ssid":"dlang","wpa_auth":7,"wpa_cipher":4,"wpa_id":1},
                  {"ssid":"DDJP2","wpa_auth":7,"wpa_cipher":4,"wpa_id":2},
                  {"ssid":"dlang-phone2","wpa_auth":7,"wpa_cipher":4,"wpa_id":3}
                ]
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun hotspotScanThatIsNoLongerCurrentDoesNotApply() {
        assertTrue(hotspotScanStillCurrent(1, 1))
        assertFalse(hotspotScanStillCurrent(1, 2))
    }

    @Test
    fun joinedLinkWithoutGatewayIgnoresPreviousDhcpServer() {
        assertEquals(
            CAST_HOTSPOT_ADDRESS,
            chromecastAddressOnJoinedLink(null, "192.168.1.1"),
        )
        assertEquals(
            CAST_HOTSPOT_ADDRESS,
            chromecastAddressOnJoinedLink("", "10.0.0.1"),
        )
    }

    @Test
    fun destroyedSetupScreenDoesNotReleaseHotspotOnFailedRead() {
        assertTrue(failedCastReadReleasesHotspot(hotspotPath = true, screenStillOpen = true))
        assertFalse(failedCastReadReleasesHotspot(hotspotPath = true, screenStillOpen = false))
        assertFalse(failedCastReadReleasesHotspot(hotspotPath = false, screenStillOpen = true))
    }
}
