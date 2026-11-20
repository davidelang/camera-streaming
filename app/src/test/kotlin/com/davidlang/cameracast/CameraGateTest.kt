package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraGateTest {
    @Test
    fun permissionAndEachFaultHaveTheirSentence() {
        assertEquals(
            "Camera Cast is a camera app and cannot work without camera access.",
            cameraAccessSentence(),
        )
        assertEquals(
            "A device administrator has turned the camera off.",
            cameraOpenFaultSentence(CameraOpenFault.Administrator),
        )
        assertEquals(
            "This phone has no camera Camera Cast can use.",
            cameraOpenFaultSentence(CameraOpenFault.NoCamera),
        )
        assertEquals(
            "Another app is using the camera.",
            cameraOpenFaultSentence(CameraOpenFault.InUse),
        )
        assertEquals(
            "The camera could not be opened.",
            cameraOpenFaultSentence(CameraOpenFault.CouldNotOpen),
        )
    }
}
