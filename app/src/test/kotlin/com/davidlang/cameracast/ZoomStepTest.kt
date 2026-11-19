package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomStepTest {
    @Test
    fun stepsAndClampsLinearZoom() {
        assertEquals(0.52f, ZoomStep.next(0.50f, 0.02f), 0.0001f)
        assertEquals(0.56f, ZoomStep.next(0.50f, 0.06f), 0.0001f)
        assertEquals(0.48f, ZoomStep.next(0.50f, -0.02f), 0.0001f)
        assertEquals(0.44f, ZoomStep.next(0.50f, -0.06f), 0.0001f)
        assertEquals(1f, ZoomStep.next(0.99f, 0.02f), 0f)
        assertEquals(0f, ZoomStep.next(0.01f, -0.02f), 0f)
    }
}
