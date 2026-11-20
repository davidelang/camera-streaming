package com.davidlang.cameracast

/**
 * The camera stays open in the background only while a take is open or another
 * display is live. A failed presentation is not a picture and is not a mirror.
 */
fun outputKeepsCamera(facts: OutputFacts): Boolean =
    facts.presentationShowing || facts.wirelessRouteSelected || facts.externalWithoutPresentation

fun sessionStaysUp(phase: Phase, facts: OutputFacts): Boolean = when (phase) {
    Phase.Recording, Phase.Paused, Phase.Finalizing -> true
    else -> outputKeepsCamera(facts)
}

/** Write storage is required only on API 23 through 28. Later versions are not greyed for it. */
fun storageDeniesRecording(sdk: Int, writeGranted: Boolean): Boolean =
    sdk in 23..28 && !writeGranted
