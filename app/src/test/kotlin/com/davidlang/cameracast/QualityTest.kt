package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityTest {
    private val supported = listOf(
        FrameSize(1280, 720),
        FrameSize(1920, 1080),
        FrameSize(3840, 2160),
    )

    @Test
    fun highestSupportedSizeAndALowerCap() {
        assertEquals(FrameSize(3840, 2160), selectRecordingSize(supported, null))
        assertEquals(FrameSize(1920, 1080), selectRecordingSize(supported, FrameSize(1920, 1080)))
        assertEquals(FrameSize(1280, 720), selectRecordingSize(supported, FrameSize(1600, 900)))
    }

    @Test
    fun previewKeepsRecordedShapeAndMayLowerResolution() {
        val supported = listOf(
            FrameSize(1280, 720),
            FrameSize(1440, 1080),
            FrameSize(1920, 1080),
            FrameSize(3840, 2160),
            FrameSize(4000, 3000),
        )
        val wide = FrameSize(3840, 2160)
        assertEquals(wide, previewSizeForRecording(supported, wide, null))
        assertEquals(FrameSize(1920, 1080), previewSizeForRecording(supported, wide, FrameSize(1920, 1080)))
        assertEquals(FrameSize(1920, 1080), previewSizeForRecording(supported, wide, FrameSize(1080, 1920)))
        val fourByThree = FrameSize(4000, 3000)
        assertEquals(FrameSize(1440, 1080), previewSizeForRecording(supported, fourByThree, FrameSize(1920, 1080)))
        assertEquals(FrameSize(1440, 1080), cappedRecordingBox(fourByThree, FrameSize(1920, 1080)))
        assertEquals(wide, cappedRecordingBox(wide, null))
        val ordered = orderPreviewSizes(supported, fourByThree, FrameSize(1920, 1080))
        assertEquals(FrameSize(1440, 1080), ordered.first())
        assertTrue(sameShape(ordered.first(), fourByThree))
        assertFalse(sameShape(FrameSize(1920, 1080), fourByThree))
    }
}
