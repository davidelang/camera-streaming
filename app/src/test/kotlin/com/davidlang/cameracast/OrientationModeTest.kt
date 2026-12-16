package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationModeTest {
    @Test
    fun missingAndUnknownDefaultToLandscape() {
        assertEquals(ORI_LANDSCAPE, canonicalOrientation(null))
        assertEquals(ORI_LANDSCAPE, canonicalOrientation("not-a-saved-mode"))
    }
}
