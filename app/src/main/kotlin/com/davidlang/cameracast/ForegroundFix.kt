package com.davidlang.cameracast

import android.location.Location

/**
 * Latest fix while the activity is resumed. The service reads it once at take start.
 * Nothing here is written from the background.
 */
object ForegroundFix {
    @Volatile var foreground: Boolean = false
    @Volatile var latitude: Double? = null
    @Volatile var longitude: Double? = null
    @Volatile var timeMs: Long = 0L

    fun update(location: Location) {
        latitude = location.latitude
        longitude = location.longitude
        timeMs = location.time
    }
}
