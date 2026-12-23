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
}
