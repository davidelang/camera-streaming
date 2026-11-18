package com.davidlang.cameracast

import org.junit.Assert.assertEquals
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
}
