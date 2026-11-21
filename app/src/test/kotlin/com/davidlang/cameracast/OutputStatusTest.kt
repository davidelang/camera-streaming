package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputStatusTest {
    @Test
    fun overlayWordIsCameraOrMirror() {
        assertEquals(
            "camera",
            outputSentence(chooseOutput(OutputFacts(false, false, false, false))),
        )
        assertEquals(
            "camera",
            outputSentence(chooseOutput(OutputFacts(true, true, true, true))),
        )
        assertEquals(
            "mirror",
            outputSentence(chooseOutput(OutputFacts(false, true, true, false))),
        )
        assertEquals(
            "mirror",
            outputSentence(chooseOutput(OutputFacts(false, true, false, true))),
        )
        assertEquals(
            "mirror",
            outputSentence(chooseOutput(OutputFacts(false, false, true, false))),
        )
        assertEquals("camera", outputSentence(OutputCase.PhoneScreen))
        assertEquals("camera", outputSentence(OutputCase.SeparatePicture))
        assertEquals("mirror", outputSentence(OutputCase.WirelessCopy))
        assertEquals("mirror", outputSentence(OutputCase.CableNotSeparate))
    }

    @Test
    fun exitFitsA1280x720LandscapeColumn() {
        val columnPx = 208
        val screenPx = 720
        assertTrue(overlayColumnPx(columnPx) <= screenPx)
        assertTrue(overlayColumnPx(columnPx, statusLines = 4) > screenPx)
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

/** Vertical size of the overlay body with no lens row. Buttons are 48dp at the Armor density. */
private fun overlayColumnPx(columnPx: Int, statusLines: Int = 1): Int {
    if (columnPx < 1) return Int.MAX_VALUE
    val button = 96
    val progress = 48
    val pad = 16
    val line = 28
    return pad + statusLines * line + progress + 6 * button
}
