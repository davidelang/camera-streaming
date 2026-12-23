package com.davidlang.cameracast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLifetimeTest {
    @Test
    fun outputKeepsCameraOnlyWhilePresentationShowing() {
        assertFalse(outputKeepsCamera(OutputFacts(false, false, false, false)))
        assertFalse(outputKeepsCamera(OutputFacts(false, false, false, true)))
        assertTrue(outputKeepsCamera(OutputFacts(true, false, false, false)))
        assertFalse(outputKeepsCamera(OutputFacts(false, true, false, false)))
        assertFalse(outputKeepsCamera(OutputFacts(false, false, true, false)))
        assertTrue(outputKeepsCamera(OutputFacts(true, true, true, true)))
        assertTrue(outputKeepsCamera(OutputFacts(false, false, false, false, airPlayLive = true)))
        assertTrue(outputKeepsCamera(OutputFacts(false, false, false, false, dlnaLive = true)))
    }

    @Test
    fun sessionStaysUpWhileRecordingOrShowingPresentation() {
        val none = OutputFacts(false, false, false, false)
        val cast = OutputFacts(false, true, false, false)
        val cable = OutputFacts(false, false, true, false)
        val shown = OutputFacts(true, false, false, false)
        assertFalse(sessionStaysUp(Phase.Idle, none))
        assertFalse(sessionStaysUp(Phase.Preview, none))
        assertTrue(sessionStaysUp(Phase.Recording, none))
        assertTrue(sessionStaysUp(Phase.Paused, none))
        assertTrue(sessionStaysUp(Phase.Finalizing, none))
        assertFalse(sessionStaysUp(Phase.Preview, cast))
        assertFalse(sessionStaysUp(Phase.Preview, cable))
        assertTrue(sessionStaysUp(Phase.Preview, shown))
        assertTrue(sessionStaysUp(Phase.Preview, OutputFacts(false, false, false, false, airPlayLive = true)))
        assertTrue(sessionStaysUp(Phase.Preview, OutputFacts(false, false, false, false, dlnaLive = true)))
        assertTrue(sessionStaysUp(Phase.Recording, cast))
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
