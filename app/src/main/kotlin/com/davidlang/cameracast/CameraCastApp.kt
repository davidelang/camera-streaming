package com.davidlang.cameracast

import android.app.Application

/** Installs the string context before any activity or service runs. */
class CameraCastApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppStrings.install(this)
    }
}
