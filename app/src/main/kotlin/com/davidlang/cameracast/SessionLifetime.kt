package com.davidlang.cameracast

/**
 * A showing presentation keeps the camera after Camera Cast leaves.
 * A wireless copy, a cable mirror, and a failed presentation do not.
 * Recording, paused, and finalizing stay up through [sessionStaysUp].
 */
fun outputKeepsCamera(facts: OutputFacts): Boolean =
    facts.presentationShowing || facts.airPlayLive || facts.dlnaLive

fun sessionStaysUp(phase: Phase, facts: OutputFacts): Boolean = when (phase) {
    Phase.Recording, Phase.Paused, Phase.Finalizing -> true
    else -> outputKeepsCamera(facts)
}

/** Write storage is required only on API 23 through 28. Later versions are not greyed for it. */
fun storageDeniesRecording(sdk: Int, writeGranted: Boolean): Boolean =
    sdk in 23..28 && !writeGranted
