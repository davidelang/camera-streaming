package com.davidlang.cameracast

import android.content.pm.ActivityInfo

const val ORI_LANDSCAPE = "landscape"
const val ORI_LANDSCAPE_LOCK = "landscape_lock"
const val ORI_PORTRAIT = "portrait"
const val ORI_PORTRAIT_LOCK = "portrait_lock"
const val ORI_ANY = "any"
const val ORI_ANY_LOCK = "any_lock"
const val ORI_EXTERNAL = "external"

fun canonicalOrientation(raw: String?): String = when (raw) {
    ORI_LANDSCAPE_LOCK, ORI_PORTRAIT, ORI_PORTRAIT_LOCK, ORI_ANY, ORI_ANY_LOCK, ORI_EXTERNAL -> raw
    else -> ORI_LANDSCAPE
}

/**
 * Live is the orange-dot condition: recording, or another display.
 * Locked-while-live freezes the current orientation. Match-external follows that display's long edge.
 */
fun activityOrientation(mode: String, live: Boolean, externalLandscape: Boolean?): Int {
    if (mode == ORI_EXTERNAL) {
        if (externalLandscape == null) return ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        return if (externalLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }
    return when (canonicalOrientation(mode)) {
        ORI_LANDSCAPE_LOCK ->
            if (live) ActivityInfo.SCREEN_ORIENTATION_LOCKED else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        ORI_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        ORI_PORTRAIT_LOCK ->
            if (live) ActivityInfo.SCREEN_ORIENTATION_LOCKED else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        ORI_ANY -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        ORI_ANY_LOCK ->
            if (live) ActivityInfo.SCREEN_ORIENTATION_LOCKED else ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
}
