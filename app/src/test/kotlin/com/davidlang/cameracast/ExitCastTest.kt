package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitCastTest {
    @Test
    fun exitShouldAskOnlyWhenRemoteLiveRoute() {
        assertFalse(exitShouldAsk(OutputFacts(false, false, false, false)))
        assertFalse(exitShouldAsk(OutputFacts(false, false, true, false)))
        assertFalse(exitShouldAsk(OutputFacts(true, false, false, false)))
        assertFalse(exitShouldAsk(OutputFacts(false, true, true, false, remoteLiveRoute = false)))
        assertTrue(exitShouldAsk(OutputFacts(false, true, false, false, remoteLiveRoute = true)))
        assertTrue(exitShouldAsk(OutputFacts(true, false, false, false, remoteLiveRoute = true)))
        assertTrue(exitShouldAsk(OutputFacts(false, true, true, false, remoteLiveRoute = true)))
        assertTrue(exitShouldAsk(OutputFacts(false, false, false, false, airPlayLive = true)))
        assertTrue(exitShouldAsk(OutputFacts(false, false, false, false, dlnaLive = true)))
    }

    @Test
    fun exitFollowUpLeavesWhenLocalAndAcknowledgesWhenStillRemote() {
        assertEquals(ExitFollowUp.Leave, exitFollowUp(OutputFacts(false, false, false, false)))
        assertEquals(ExitFollowUp.Leave, exitFollowUp(OutputFacts(true, true, true, false, remoteLiveRoute = false)))
        assertEquals(ExitFollowUp.Acknowledge, exitFollowUp(OutputFacts(false, true, false, false, remoteLiveRoute = true)))
        assertEquals(
            ExitFollowUp.Acknowledge,
            exitFollowUp(OutputFacts(true, false, true, false, remoteLiveRoute = true)),
        )
    }
}
