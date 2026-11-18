package com.davidlang.cameracast

/**
 * Which sentence the overlay may claim. No Android display types.
 * A showing presentation wins. A failed presentation is the cable sentence.
 * A wireless route with no presentation is a copy, even if another cable is present.
 */
enum class OutputCase {
    PhoneScreen,
    SeparatePicture,
    WirelessCopy,
    CableNotSeparate,
}

data class OutputFacts(
    val presentationShowing: Boolean,
    val wirelessRouteSelected: Boolean,
    val externalWithoutPresentation: Boolean,
    val presentationFailed: Boolean,
)

fun chooseOutput(facts: OutputFacts): OutputCase {
    if (facts.presentationShowing) return OutputCase.SeparatePicture
    if (facts.presentationFailed) return OutputCase.CableNotSeparate
    if (facts.wirelessRouteSelected) return OutputCase.WirelessCopy
    if (facts.externalWithoutPresentation) return OutputCase.CableNotSeparate
    return OutputCase.PhoneScreen
}

fun outputSentence(case: OutputCase): String = when (case) {
    OutputCase.PhoneScreen -> S("This phone's screen is the picture.")
    OutputCase.SeparatePicture -> S("The other screen shows the camera.")
    OutputCase.WirelessCopy -> S("The TV is a copy of this phone.")
    OutputCase.CableNotSeparate -> S("This cable is not showing a separate camera picture.")
}

enum class BlankScreen { None, Phone, Presentation }

/**
 * Pause blanks the file either way. The setting blanks the presentation when one
 * is showing, and the phone only when it is not.
 */
fun blankScreen(paused: Boolean, settingOn: Boolean, presentationShowing: Boolean): BlankScreen {
    if (!paused || !settingOn) return BlankScreen.None
    return if (presentationShowing) BlankScreen.Presentation else BlankScreen.Phone
}

/**
 * The preview follows the presentation display's current mode only while that
 * picture is showing and the setting is on. Otherwise the preview is unchanged.
 */
fun previewCapSize(settingOn: Boolean, presentationShowing: Boolean, mode: FrameSize?): FrameSize? {
    if (!settingOn || !presentationShowing || mode == null) return null
    if (mode.width <= 0 || mode.height <= 0) return null
    return mode
}
