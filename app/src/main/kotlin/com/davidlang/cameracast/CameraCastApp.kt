package com.davidlang.cameracast

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions

/**
 * Installs the string context before any activity or service runs.
 * Tracks whether any Camera Cast screen is started. A configuration change
 * is not leaving. There is no delay: Home, power, another app, or system
 * Cast settings drop the started count at once.
 */
class CameraCastApp : Application() {
    private var startedActivities = 0
    private var foreground = false
    private var session: SessionService? = null
    private val visibility = ArrayList<(Boolean) -> Unit>()

    fun isForeground(): Boolean = foreground

    fun session(): SessionService? = session

    fun attachSession(service: SessionService) {
        session = service
    }

    fun detachSession(service: SessionService) {
        if (session == service) session = null
    }

    fun addVisibilityListener(listener: (Boolean) -> Unit) {
        visibility.add(listener)
    }

    fun removeVisibilityListener(listener: (Boolean) -> Unit) {
        visibility.remove(listener)
    }

    override fun onCreate() {
        super.onCreate()
        AppStrings.install(this)
        if (airPlaySenderAvailable(android.os.Build.VERSION.SDK_INT)) {
            com.henry.kite.airplay.discovery.WifiNetworkResolver.init(this)
        }
        // Play build: reconnects to Google Play only to finish a tip started and not finished.
        TipSection.finishStartedTip(this)
        DynamicColors.applyToActivitiesIfAvailable(
            this,
            DynamicColorsOptions.Builder()
                .setPrecondition { activity, _ -> activity !is MainActivity }
                .build(),
        )
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                if (!foreground) {
                    foreground = true
                    dispatch(true)
                }
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0 && !activity.isChangingConfigurations) {
                    foreground = false
                    dispatch(false)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun dispatch(nowForeground: Boolean) {
        for (listener in visibility.toList()) listener(nowForeground)
        if (!nowForeground) session?.onAppBackground()
    }
}
