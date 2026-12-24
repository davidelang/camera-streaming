package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverPickerTest {
    @Test
    fun pictureChoiceDefaultsToTheCamera() {
        assertEquals(PICTURE_CAMERA, defaultPictureChoice())
        assertEquals(PICTURE_CAMERA, canonicalPictureChoice(null))
        assertEquals(PICTURE_CAMERA, canonicalPictureChoice(""))
        assertEquals(PICTURE_CAMERA, canonicalPictureChoice("other"))
        assertEquals(PICTURE_PHONE, canonicalPictureChoice(PICTURE_PHONE))
        assertFalse(pictureCopiesPhone(defaultPictureChoice()))
        assertTrue(pictureCopiesPhone(PICTURE_PHONE))
    }

    @Test
    fun choosingASecondReceiverStopsTheFirst() {
        val phone = phoneReceiver()
        val cast = ReceiverChoice(ReceiverKind.Route, "cast-1")
        val hdmi = ReceiverChoice(ReceiverKind.Display, "4")
        val afterCast = chooseReceiver(phone, cast)
        assertEquals(cast, afterCast)
        val afterHdmi = chooseReceiver(afterCast, hdmi)
        assertEquals(hdmi, afterHdmi)
        assertTrue(receiverStopped(afterCast, afterHdmi))
        val afterPhone = chooseReceiver(afterHdmi, phone)
        assertEquals(phone, afterPhone)
        assertTrue(receiverStopped(afterHdmi, afterPhone))
        assertFalse(receiverStopped(phone, phone))
    }

    @Test
    fun hdmiMicrophoneOnOnlyWhenRecordAudioIsOn() {
        assertFalse(hdmiMicrophoneOn(false, true))
        assertFalse(hdmiMicrophoneOn(true, false))
        assertFalse(hdmiMicrophoneOn(false, false))
        assertTrue(hdmiMicrophoneOn(true, true))
    }

    @Test
    fun openingTakeIsNotHdmiPreview() {
        assertTrue(hdmiOpeningTakeHoldsMic(openingTake = true, takeAssigned = false))
        assertFalse(hdmiOpeningTakeHoldsMic(openingTake = true, takeAssigned = true))
        assertFalse(hdmiOpeningTakeHoldsMic(openingTake = false, takeAssigned = false))
        val opening = hdmiMicPlan(
            allowed = true,
            openingTake = true,
            takeAssigned = false,
            recording = false,
            movieUsb = false,
            takeRate = Chirp.SAMPLE_RATE,
            takeChannels = 1,
            usbRate = Chirp.SAMPLE_RATE,
            usbChannels = 1,
        )
        assertEquals(HdmiMicMode.HoldForTake, opening.mode)
        val preview = hdmiMicPlan(
            allowed = true,
            openingTake = false,
            takeAssigned = false,
            recording = false,
            movieUsb = false,
            takeRate = Chirp.SAMPLE_RATE,
            takeChannels = 1,
            usbRate = Chirp.SAMPLE_RATE,
            usbChannels = 1,
        )
        assertEquals(HdmiMicMode.PreviewCapture, preview.mode)
        val assigned = hdmiMicPlan(
            allowed = true,
            openingTake = true,
            takeAssigned = true,
            recording = true,
            movieUsb = false,
            takeRate = Chirp.SAMPLE_RATE,
            takeChannels = 1,
            usbRate = Chirp.SAMPLE_RATE,
            usbChannels = 1,
        )
        assertEquals(HdmiMicMode.TakeTap, assigned.mode)
    }

    @Test
    fun settingsMicChangeDuringTakeKeepsHdmiFormat() {
        assertTrue(hdmiTakeHoldsMic(openingTake = false, takeLive = true, takeAssigned = true))
        assertEquals("usb", hdmiMovieMicId(takeHoldsMic = true, storedMic = "", takeMic = "usb"))
        assertEquals("", hdmiMovieMicId(takeHoldsMic = false, storedMic = "", takeMic = "usb"))
        val duringTake = hdmiMicPlan(
            allowed = true,
            openingTake = false,
            takeAssigned = true,
            recording = true,
            movieUsb = true,
            takeRate = 44_100,
            takeChannels = 2,
            usbRate = Chirp.SAMPLE_RATE,
            usbChannels = 1,
        )
        assertEquals(HdmiMicMode.TakeTap, duringTake.mode)
        assertEquals(44_100, duringTake.rate)
        assertEquals(2, duringTake.channels)
        val afterStoredChange = hdmiMicPlan(
            allowed = true,
            openingTake = false,
            takeAssigned = true,
            recording = true,
            movieUsb = false,
            takeRate = 44_100,
            takeChannels = 2,
            usbRate = Chirp.SAMPLE_RATE,
            usbChannels = 1,
        )
        assertEquals(HdmiMicMode.TakeTap, afterStoredChange.mode)
        assertEquals(44_100, afterStoredChange.rate)
        assertEquals(2, afterStoredChange.channels)
    }

    @Test
    fun usbLeaveRefreshesHdmiMicrophone() {
        assertTrue(hdmiRefreshOnUsbLeave())
        val usbPreview = hdmiMicPlan(
            allowed = true,
            openingTake = false,
            takeAssigned = false,
            recording = false,
            movieUsb = true,
            takeRate = Chirp.SAMPLE_RATE,
            takeChannels = 1,
            usbRate = 44_100,
            usbChannels = 2,
        )
        assertEquals(HdmiMicMode.UsbPreview, usbPreview.mode)
        assertEquals(44_100, usbPreview.rate)
        assertEquals(2, usbPreview.channels)
        val afterLeavePreview = hdmiMicPlan(
            allowed = true,
            openingTake = false,
            takeAssigned = false,
            recording = false,
            movieUsb = false,
            takeRate = Chirp.SAMPLE_RATE,
            takeChannels = 1,
            usbRate = 44_100,
            usbChannels = 2,
        )
        assertEquals(HdmiMicMode.PreviewCapture, afterLeavePreview.mode)
        assertEquals(Chirp.SAMPLE_RATE, afterLeavePreview.rate)
        assertEquals(1, afterLeavePreview.channels)
        val staleTake = hdmiTakeTapFormat(
            usbAudioOpen = false,
            takeRate = 44_100,
            takeChannels = 2,
        )
        assertEquals(Chirp.SAMPLE_RATE, staleTake.rate)
        assertEquals(1, staleTake.channels)
        val heldUsb = hdmiTakeTapFormat(
            usbAudioOpen = true,
            takeRate = 44_100,
            takeChannels = 2,
        )
        assertEquals(44_100, heldUsb.rate)
        assertEquals(2, heldUsb.channels)
        val afterLeaveTake = hdmiMicPlan(
            allowed = true,
            openingTake = false,
            takeAssigned = true,
            recording = true,
            movieUsb = false,
            takeRate = staleTake.rate,
            takeChannels = staleTake.channels,
            usbRate = 44_100,
            usbChannels = 2,
        )
        assertEquals(HdmiMicMode.TakeTap, afterLeaveTake.mode)
        assertEquals(Chirp.SAMPLE_RATE, afterLeaveTake.rate)
        assertEquals(1, afterLeaveTake.channels)
    }

    @Test
    fun airPlayLoadsOnlyOnSupportedApi() {
        assertFalse(airPlaySenderAvailable(23))
        assertFalse(airPlaySenderAvailable(28))
        assertTrue(airPlaySenderAvailable(29))
        assertTrue(airPlaySenderAvailable(36))
        assertFalse(airPlayMicrophoneOn(true, false))
        assertTrue(airPlayMicrophoneOn(true, true))
        assertFalse(airPlayMicrophoneOn(false, true))
        assertTrue(airPlayPinWaiting(AirPlayPinPhase.Waiting))
        assertFalse(airPlayPinWaiting(AirPlayPinPhase.None))
    }

    @Test
    fun airPlayScanWaitsForCameraPermission() {
        assertFalse(
            airPlayScanAskAllowed(
                sdk = 29,
                cameraGranted = false,
                permissionRequestInFlight = false,
                scanPermissionMissing = true,
                scanAskAnswered = false,
            ),
        )
        assertFalse(
            airPlayScanAskAllowed(
                sdk = 29,
                cameraGranted = true,
                permissionRequestInFlight = true,
                scanPermissionMissing = true,
                scanAskAnswered = false,
            ),
        )
        assertTrue(
            airPlayScanAskAllowed(
                sdk = 29,
                cameraGranted = true,
                permissionRequestInFlight = false,
                scanPermissionMissing = true,
                scanAskAnswered = false,
            ),
        )
        assertFalse(
            airPlayScanAskAllowed(
                sdk = 23,
                cameraGranted = true,
                permissionRequestInFlight = false,
                scanPermissionMissing = true,
                scanAskAnswered = false,
            ),
        )
        assertFalse(
            airPlayScanAskAllowed(
                sdk = 28,
                cameraGranted = true,
                permissionRequestInFlight = false,
                scanPermissionMissing = true,
                scanAskAnswered = false,
            ),
        )
        assertFalse(
            airPlayScanAskAllowed(
                sdk = 29,
                cameraGranted = true,
                permissionRequestInFlight = false,
                scanPermissionMissing = true,
                scanAskAnswered = true,
            ),
        )
        assertFalse(
            airPlayScanAskAllowed(
                sdk = 29,
                cameraGranted = true,
                permissionRequestInFlight = false,
                scanPermissionMissing = false,
                scanAskAnswered = false,
            ),
        )
    }

    @Test
    fun openingTakeStopsAirPlayOwnCapture() {
        assertTrue(
            airPlayCaptureOwn(
                microphoneOn = true,
                openingTake = false,
                takeAssigned = false,
                movieUsb = false,
            ),
        )
        assertFalse(
            airPlayCaptureOwn(
                microphoneOn = true,
                openingTake = true,
                takeAssigned = false,
                movieUsb = false,
            ),
        )
        assertFalse(
            airPlayCaptureOwn(
                microphoneOn = true,
                openingTake = true,
                takeAssigned = true,
                movieUsb = false,
            ),
        )
        assertFalse(
            airPlayCaptureOwn(
                microphoneOn = false,
                openingTake = false,
                takeAssigned = false,
                movieUsb = false,
            ),
        )
        assertFalse(
            airPlayCaptureOwn(
                microphoneOn = true,
                openingTake = false,
                takeAssigned = false,
                movieUsb = true,
            ),
        )
    }

    @Test
    fun airPlayRowAppearsInThePickerList() {
        val device = DetectedAirPlay("10.0.0.8:7000", "Living Room")
        val listed = listedReceivers(
            emptyList(),
            emptyList(),
            listOf(device),
            airPlayAvailable = true,
        )
        assertEquals(2, listed.size)
        assertEquals(ReceiverKind.AirPlay, listed[1].choice.kind)
        assertEquals("10.0.0.8:7000", listed[1].choice.id)
        assertEquals("Living Room", listed[1].name)
        val hidden = listedReceivers(
            emptyList(),
            emptyList(),
            listOf(device),
            airPlayAvailable = false,
        )
        assertEquals(1, hidden.size)
        assertEquals(ReceiverKind.Phone, hidden[0].choice.kind)
    }

    @Test
    fun dlnaRowAppearsInThePickerList() {
        val device = DetectedDlna(
            "http://10.0.0.9:1400/ctl/AVTransport",
            "Living Room TV",
            "http://10.0.0.9:1400/ctl/AVTransport",
            "10.0.0.9",
        )
        val listed = listedReceivers(
            emptyList(),
            emptyList(),
            dlna = listOf(device),
        )
        assertEquals(2, listed.size)
        assertEquals(ReceiverKind.Dlna, listed[1].choice.kind)
        assertEquals("http://10.0.0.9:1400/ctl/AVTransport", listed[1].choice.id)
        assertEquals("Living Room TV", listed[1].name)
    }

    @Test
    fun dlnaStaleConnectDoesNotStopNewerPlay() {
        val tv = "http://10.0.0.9:1400/ctl/AVTransport"
        val other = "http://10.0.0.8:1400/ctl/AVTransport"
        assertFalse(dlnaStaleConnectMayStop(tv, tv))
        assertTrue(dlnaStaleConnectMayStop(tv, other))
        assertTrue(dlnaStaleConnectMayStop(tv, ""))
    }

    @Test
    fun dlnaHaltDoesNotWaitOnSoap() {
        assertFalse(dlnaHaltWaitsOnSoap())
    }

    @Test
    fun dlnaHaltStopReachesSameRendererUntilClaimed() {
        val tv = "http://10.0.0.9:1400/ctl/AVTransport"
        val other = "http://10.0.0.8:1400/ctl/AVTransport"
        assertTrue(dlnaHaltMayStop(tv, tv, currentSessionHasControl = false))
        assertFalse(dlnaHaltMayStop(tv, tv, currentSessionHasControl = true))
        assertTrue(dlnaHaltMayStop(tv, other, currentSessionHasControl = true))
        assertTrue(dlnaHaltMayStop(tv, "", currentSessionHasControl = false))
    }

    @Test
    fun dlnaFailedPlayLeavesSession() {
        assertTrue(dlnaFailedPlay(soapOk = false, fetched = true))
        assertTrue(dlnaFailedPlay(soapOk = true, fetched = false))
        assertFalse(dlnaFailedPlay(soapOk = true, fetched = true))
        val recording = OutputFacts(false, false, false, false)
        assertTrue(sessionStaysUp(Phase.Recording, recording))
        assertFalse(outputKeepsCamera(recording))
    }

    @Test
    fun dlnaLanUrlUsesWifiIpv4() {
        assertTrue(
            dlnaWifiLanAddress(
                onWifiNetwork = true,
                ipv4 = true,
                loopback = false,
                up = true,
            ),
        )
        assertFalse(
            dlnaWifiLanAddress(
                onWifiNetwork = false,
                ipv4 = true,
                loopback = false,
                up = true,
            ),
        )
        assertFalse(
            dlnaWifiLanAddress(
                onWifiNetwork = true,
                ipv4 = true,
                loopback = true,
                up = true,
            ),
        )
    }

    @Test
    fun dlnaMissedSearchKeepsRenderer() {
        val tv = DetectedDlna(
            "http://10.0.0.9:1400/ctl/AVTransport",
            "Living Room TV",
            "http://10.0.0.9:1400/ctl/AVTransport",
            "10.0.0.9",
        )
        val first = dlnaMergeSearchRound(emptyMap(), emptyMap(), mapOf(tv.id to tv))
        assertEquals(tv, first.first[tv.id])
        val afterMiss = dlnaMergeSearchRound(first.first, first.second, emptyMap())
        assertEquals(tv, afterMiss.first[tv.id])
        val afterStayAbsent = dlnaMergeSearchRound(afterMiss.first, afterMiss.second, emptyMap())
        assertEquals(null, afterStayAbsent.first[tv.id])
    }

    @Test
    fun dlnaAudioOnlyRendererStaysOut() {
        assertFalse(dlnaKeepRenderer(false))
        assertTrue(dlnaKeepRenderer(true))
        assertFalse(dlnaKeepRenderer(dlnaConfirmedVideo(null, null)))
        assertFalse(dlnaKeepRenderer(dlnaConfirmedVideo(null, false)))
        assertTrue(dlnaKeepRenderer(dlnaConfirmedVideo(null, true)))
        assertTrue(dlnaKeepRenderer(dlnaConfirmedVideo(true, null)))
        assertFalse(dlnaKeepRenderer(dlnaConfirmedVideo(false, true)))
    }
}
