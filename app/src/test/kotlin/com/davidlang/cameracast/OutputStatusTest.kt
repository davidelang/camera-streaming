package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputStatusTest {
    @Test
    fun fourStatusSentences() {
        assertEquals(
            "This phone's screen is the picture.",
            outputSentence(chooseOutput(OutputFacts(false, false, false, false))),
        )
        assertEquals(
            "The other screen shows the camera.",
            outputSentence(chooseOutput(OutputFacts(true, true, true, true))),
        )
        assertEquals(
            "The TV is a copy of this phone.",
            outputSentence(chooseOutput(OutputFacts(false, true, true, false))),
        )
        assertEquals(
            "This cable is not showing a separate camera picture.",
            outputSentence(chooseOutput(OutputFacts(false, true, false, true))),
        )
        assertEquals(
            "This cable is not showing a separate camera picture.",
            outputSentence(chooseOutput(OutputFacts(false, false, true, false))),
        )
    }

    @Test
    fun blankScreenFollowsPresentation() {
        assertEquals(BlankScreen.None, blankScreen(false, true, true))
        assertEquals(BlankScreen.None, blankScreen(true, false, true))
        assertEquals(BlankScreen.None, blankScreen(true, false, false))
        assertEquals(BlankScreen.Phone, blankScreen(true, true, false))
        assertEquals(BlankScreen.Presentation, blankScreen(true, true, true))
    }

    @Test
    fun previewCapOnlyWhilePresentationShows() {
        val mode = FrameSize(1920, 1080)
        assertEquals(null, previewCapSize(false, true, mode))
        assertEquals(null, previewCapSize(true, false, mode))
        assertEquals(null, previewCapSize(true, true, null))
        assertEquals(null, previewCapSize(true, true, FrameSize(0, 1080)))
        assertEquals(mode, previewCapSize(true, true, mode))
    }

    @Test
    fun orangeDotMatchesRecordingPresentationAndForegroundMirror() {
        assertFalse(orangeDotLit(false, false, false, true))
        assertTrue(orangeDotLit(true, false, false, false))
        assertTrue(orangeDotLit(false, true, false, false))
        assertTrue(orangeDotLit(false, false, true, true))
        assertFalse(orangeDotLit(false, false, true, false))
        val cast = OutputFacts(false, true, false, false)
        val cable = OutputFacts(false, false, true, false)
        val shown = OutputFacts(true, true, true, false)
        assertTrue(mirrorRouteUp(cast))
        assertTrue(mirrorRouteUp(cable))
        assertFalse(mirrorRouteUp(shown))
    }
}
