package com.davidlang.cameracast

import android.content.Context

/**
 * Only writer of session preferences and the first-run flag.
 * Each read comes from storage. There is no second copy.
 */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    var landscapeLock: Boolean
        get() = prefs.getBoolean(LANDSCAPE, true)
        set(value) {
            prefs.edit().putBoolean(LANDSCAPE, value).commit()
        }

    var preferFront: Boolean
        get() = prefs.getBoolean(FRONT, false)
        set(value) {
            prefs.edit().putBoolean(FRONT, value).commit()
        }

    var rearIntrinsic: Float
        get() = prefs.getFloat(REAR, 1f)
        set(value) {
            prefs.edit().putFloat(REAR, value).commit()
        }

    var recordAudio: Boolean
        get() = prefs.getBoolean(AUDIO, true)
        set(value) {
            prefs.edit().putBoolean(AUDIO, value).commit()
        }

    var volumeBump: Boolean
        get() = prefs.getBoolean(VOLUME_BUMP, true)
        set(value) {
            prefs.edit().putBoolean(VOLUME_BUMP, value).commit()
        }

    var blankPreviewOnPause: Boolean
        get() = prefs.getBoolean(BLANK, false)
        set(value) {
            prefs.edit().putBoolean(BLANK, value).commit()
        }

    var capPreviewToDisplay: Boolean
        get() = prefs.getBoolean(PREVIEW_CAP, false)
        set(value) {
            prefs.edit().putBoolean(PREVIEW_CAP, value).commit()
        }

    var previewFourByThree: Boolean
        get() = prefs.getBoolean(PREVIEW_4_3, false)
        set(value) {
            prefs.edit().putBoolean(PREVIEW_4_3, value).commit()
        }

    var qualityCap: FrameSize?
        get() {
            val raw = prefs.getString(CAP, "") ?: ""
            val parts = raw.split("x")
            if (parts.size != 2) return null
            val w = parts[0].toIntOrNull() ?: return null
            val h = parts[1].toIntOrNull() ?: return null
            if (w <= 0 || h <= 0) return null
            return FrameSize(w, h)
        }
        set(value) {
            val text = if (value == null) "" else "${value.width}x${value.height}"
            prefs.edit().putString(CAP, text).commit()
        }

    var manualSeen: Boolean
        get() = prefs.getBoolean(MANUAL, false)
        set(value) {
            prefs.edit().putBoolean(MANUAL, value).commit()
        }

    var micWarned: Boolean
        get() = prefs.getBoolean(MIC, false)
        set(value) {
            prefs.edit().putBoolean(MIC, value).commit()
        }

    var fullScreen: Boolean
        get() = prefs.getBoolean(FULL_SCREEN, false)
        set(value) {
            prefs.edit().putBoolean(FULL_SCREEN, value).commit()
        }

    var overlayAutoHide: Boolean
        get() = prefs.getBoolean(OVERLAY_HIDE, true)
        set(value) {
            prefs.edit().putBoolean(OVERLAY_HIDE, value).commit()
        }

    var overlaySeconds: Int
        get() {
            val value = prefs.getInt(OVERLAY_SECONDS, 5)
            return if (value < 1) 5 else value
        }
        set(value) {
            prefs.edit().putInt(OVERLAY_SECONDS, value).commit()
        }

    var cameraTipSeen: Boolean
        get() = prefs.getBoolean(TIP_SEEN, false)
        set(value) {
            prefs.edit().putBoolean(TIP_SEEN, value).commit()
        }

    var cameraAsked: Boolean
        get() = prefs.getBoolean(CAMERA_ASKED, false)
        set(value) {
            prefs.edit().putBoolean(CAMERA_ASKED, value).commit()
        }

    var noteWarned: Boolean
        get() = prefs.getBoolean(NOTE_WARNED, false)
        set(value) {
            prefs.edit().putBoolean(NOTE_WARNED, value).commit()
        }

    private companion object {
        const val NAME = "session"
        const val LANDSCAPE = "landscape_lock"
        const val FRONT = "prefer_front"
        const val REAR = "rear_intrinsic"
        const val AUDIO = "record_audio"
        const val VOLUME_BUMP = "volume_bump"
        const val BLANK = "blank_preview"
        const val PREVIEW_CAP = "cap_preview_to_display"
        const val PREVIEW_4_3 = "preview_4_3"
        const val CAP = "quality_cap"
        const val MANUAL = "manual_seen"
        const val MIC = "mic_warned"
        const val FULL_SCREEN = "full_screen"
        const val OVERLAY_HIDE = "overlay_auto_hide"
        const val OVERLAY_SECONDS = "overlay_seconds"
        const val TIP_SEEN = "camera_tip_seen"
        const val CAMERA_ASKED = "camera_asked"
        const val NOTE_WARNED = "note_warned"
    }
}
