package com.davidlang.cameracast

/** Kite's sender needs Android 10. Older phones keep recording without it. */
const val AIRPLAY_MIN_SDK = 29

fun airPlaySenderAvailable(sdk: Int): Boolean = sdk >= AIRPLAY_MIN_SDK

/** AirPlay carries the movie microphone only while the session is up and Record audio is on. */
fun airPlayMicrophoneOn(airPlayLive: Boolean, recordAudio: Boolean): Boolean =
    airPlayLive && recordAudio

enum class AirPlayPinPhase { None, Waiting, Answered, Cancelled }

fun airPlayPinWaiting(phase: AirPlayPinPhase): Boolean = phase == AirPlayPinPhase.Waiting
