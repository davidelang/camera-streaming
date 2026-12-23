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
    /** Selected live-video route is remote, including when that route has a presentation display. */
    val remoteLiveRoute: Boolean = false,
    /** An AirPlay session is connected and sending. */
    val airPlayLive: Boolean = false,
    /** A DLNA stream is live. */
    val dlnaLive: Boolean = false,
)

/** Ask on the way out when a remote live-video route, a live AirPlay session, or a live DLNA stream is up. A cable display does not ask. */
fun exitShouldAsk(facts: OutputFacts): Boolean = facts.remoteLiveRoute || facts.airPlayLive || facts.dlnaLive

enum class ExitFollowUp { Leave, Acknowledge }

/** Leave when the route is no longer remote. Acknowledge when it is still remote. */
fun exitFollowUp(facts: OutputFacts): ExitFollowUp =
    if (facts.remoteLiveRoute || facts.airPlayLive || facts.dlnaLive) ExitFollowUp.Acknowledge else ExitFollowUp.Leave

fun chooseOutput(facts: OutputFacts): OutputCase {
    if (facts.presentationShowing) return OutputCase.SeparatePicture
    if (facts.airPlayLive || facts.dlnaLive) return OutputCase.SeparatePicture
    if (facts.presentationFailed) return OutputCase.CableNotSeparate
    if (facts.wirelessRouteSelected) return OutputCase.WirelessCopy
    if (facts.externalWithoutPresentation) return OutputCase.CableNotSeparate
    return OutputCase.PhoneScreen
}

/** One word. The phone and a presentation are the picture. A copy route is a mirror. */
fun outputSentence(case: OutputCase): String = when (case) {
    OutputCase.PhoneScreen, OutputCase.SeparatePicture -> S("camera")
    OutputCase.WirelessCopy, OutputCase.CableNotSeparate -> S("mirror")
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
 * The display mode is a resolution ceiling only while a presentation is showing
 * and the setting is on. It may lower the preview. It does not change the
 * recorded frame's shape. Otherwise the preview is unchanged.
 */
fun previewCapSize(settingOn: Boolean, presentationShowing: Boolean, mode: FrameSize?): FrameSize? {
    if (!settingOn || !presentationShowing || mode == null) return null
    if (mode.width <= 0 || mode.height <= 0) return null
    return mode
}

/** A wireless copy or a cable that is not its own picture. A showing presentation is separate. */
fun mirrorRouteUp(facts: OutputFacts): Boolean =
    !facts.presentationShowing &&
        (facts.wirelessRouteSelected || facts.externalWithoutPresentation || facts.presentationFailed)

/**
 * Lit while recording (including paused), while a presentation is showing,
 * and while a cast or cable mirror is up and this app is in the foreground.
 * Not lit while only aiming.
 */
fun orangeDotLit(
    recordingOrPaused: Boolean,
    presentationShowing: Boolean,
    mirrorUp: Boolean,
    foreground: Boolean,
): Boolean {
    if (recordingOrPaused) return true
    if (presentationShowing) return true
    return mirrorUp && foreground
}

/** Locked-while-live uses the orange-dot live test, including a live AirPlay session or a live DLNA stream. */
fun orientationLive(
    recordingOrPaused: Boolean,
    presentationShowing: Boolean,
    airPlayLive: Boolean,
    mirrorUp: Boolean,
    foreground: Boolean,
    dlnaLive: Boolean = false,
): Boolean = orangeDotLit(
    recordingOrPaused,
    presentationShowing || airPlayLive || dlnaLive,
    mirrorUp,
    foreground,
)
