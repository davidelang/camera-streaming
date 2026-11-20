package com.davidlang.cameracast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLifetimeTest {
    @Test
    fun outputKeepsCameraForPresentationWirelessAndCableMirror() {
        assertFalse(outputKeepsCamera(OutputFacts(false, false, false, false)))
        assertFalse(outputKeepsCamera(OutputFacts(false, false, false, true)))
        assertTrue(outputKeepsCamera(OutputFacts(true, false, false, false)))
        assertTrue(outputKeepsCamera(OutputFacts(false, true, false, false)))
        assertTrue(outputKeepsCamera(OutputFacts(false, false, true, false)))
    }

    @Test
    fun sessionStaysUpWhileRecordingOrOutputting() {
        val none = OutputFacts(false, false, false, false)
        val cast = OutputFacts(false, true, false, false)
        assertFalse(sessionStaysUp(Phase.Idle, none))
        assertFalse(sessionStaysUp(Phase.Preview, none))
        assertTrue(sessionStaysUp(Phase.Recording, none))
        assertTrue(sessionStaysUp(Phase.Paused, none))
        assertTrue(sessionStaysUp(Phase.Finalizing, none))
        assertTrue(sessionStaysUp(Phase.Preview, cast))
        assertFalse(sessionStaysUp(Phase.Preview, OutputFacts(false, false, false, true)))
    }

    @Test
    fun storageDenialBlocksRecordingOnlyOnApi23Through28() {
        assertFalse(storageDeniesRecording(22, false))
        assertTrue(storageDeniesRecording(23, false))
        assertTrue(storageDeniesRecording(28, false))
        assertFalse(storageDeniesRecording(28, true))
        assertFalse(storageDeniesRecording(29, false))
        assertFalse(storageDeniesRecording(34, false))
    }
}
