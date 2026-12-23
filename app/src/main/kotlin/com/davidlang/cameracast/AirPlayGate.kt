package com.davidlang.cameracast

/** Kite's sender needs Android 10. Older phones keep recording without it. */
const val AIRPLAY_MIN_SDK = 29

fun airPlaySenderAvailable(sdk: Int): Boolean = sdk >= AIRPLAY_MIN_SDK

/**
 * Ask for the BLE scan permission only when AirPlay can load, the camera is
 * granted, no camera or optional-permission request is in flight, the scan
 * permission is still missing, and that ask has not already been answered.
 */
fun airPlayScanAskAllowed(
    sdk: Int,
    cameraGranted: Boolean,
    permissionRequestInFlight: Boolean,
    scanPermissionMissing: Boolean,
    scanAskAnswered: Boolean,
): Boolean =
    airPlaySenderAvailable(sdk) &&
        cameraGranted &&
        !permissionRequestInFlight &&
        scanPermissionMissing &&
        !scanAskAnswered

/** AirPlay carries the movie microphone only while the session is up and Record audio is on. */
fun airPlayMicrophoneOn(airPlayLive: Boolean, recordAudio: Boolean): Boolean =
    airPlayLive && recordAudio

/**
 * AirPlay opens the movie microphone itself only while preview owns that microphone.
 * An opening take takes the microphone first, so the movie can open it.
 */
fun airPlayCaptureOwn(
    microphoneOn: Boolean,
    openingTake: Boolean,
    takeAssigned: Boolean,
    movieUsb: Boolean,
): Boolean = microphoneOn && !openingTake && !takeAssigned && !movieUsb

enum class AirPlayPinPhase { None, Waiting, Answered, Cancelled }

fun airPlayPinWaiting(phase: AirPlayPinPhase): Boolean = phase == AirPlayPinPhase.Waiting
