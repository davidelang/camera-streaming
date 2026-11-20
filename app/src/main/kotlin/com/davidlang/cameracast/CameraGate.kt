package com.davidlang.cameracast

/** Why the camera did not open. The activity decides the permission cases itself. */
enum class CameraOpenFault {
    Administrator,
    NoCamera,
    InUse,
    CouldNotOpen,
}

fun cameraAccessSentence(): String =
    S("Camera Cast is a camera app and cannot work without camera access.")

fun cameraOpenFaultSentence(fault: CameraOpenFault): String = when (fault) {
    CameraOpenFault.Administrator -> S("A device administrator has turned the camera off.")
    CameraOpenFault.NoCamera -> S("This phone has no camera Camera Cast can use.")
    CameraOpenFault.InUse -> S("Another app is using the camera.")
    CameraOpenFault.CouldNotOpen -> S("The camera could not be opened.")
}
