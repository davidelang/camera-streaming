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

    var advancedCameras: Boolean
        get() = prefs.getBoolean(ADVANCED, advancedCamerasDefault())
        set(value) {
            prefs.edit().putBoolean(ADVANCED, value).commit()
        }

    var cameraPick: String
        get() = canonicalCameraPick(prefs.getString(CAMERA_PICK, null))
        set(value) {
            prefs.edit().putString(CAMERA_PICK, canonicalCameraPick(value)).commit()
        }

    var rearLensesAsOne: Boolean
        get() = prefs.getBoolean(REAR_ONE, rearLensesAsOneDefault())
        set(value) {
            prefs.edit().putBoolean(REAR_ONE, value).commit()
        }

    /** Each-lens selection. The session service is the only writer. */
    var selectedCameraId: String
        get() = prefs.getString(SELECTED_ID, "") ?: ""
        set(value) {
            prefs.edit().putString(SELECTED_ID, value).commit()
        }

    /** Zoom ratio for the open facing. The session service is the only writer. */
    fun zoomRatio(front: Boolean): Float {
        val value = prefs.getFloat(if (front) FRONT_ZOOM else BACK_ZOOM, 1f)
        return if (value.isFinite() && value > 0f) value else 1f
    }

    fun putZoom(front: Boolean, ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        prefs.edit().putFloat(if (front) FRONT_ZOOM else BACK_ZOOM, ratio).commit()
    }

    /** Zoom for one camera id. Used only while each lens is selected. */
    fun zoomForCamera(id: String): Float {
        if (id.isEmpty()) return 1f
        val value = prefs.getFloat(cameraZoomKey(id), 1f)
        return if (value.isFinite() && value > 0f) value else 1f
    }

    fun putZoomForCamera(id: String, ratio: Float) {
        if (id.isEmpty() || !ratio.isFinite() || ratio <= 0f) return
        prefs.edit().putFloat(cameraZoomKey(id), ratio).commit()
    }

    private fun cameraZoomKey(id: String): String = "cam_zoom_$id"

    var recordAudio: Boolean
        get() = prefs.getBoolean(AUDIO, true)
        set(value) {
            prefs.edit().putBoolean(AUDIO, value).commit()
        }

    /** Empty keeps the built-in mic, or USB audio when that camera's audio is open. */
    var movieMic: String
        get() = prefs.getString(MOVIE_MIC, "") ?: ""
        set(value) {
            prefs.edit().putString(MOVIE_MIC, value).commit()
        }

    var multiMic: Boolean
        get() = prefs.getBoolean(MULTI_MIC, false)
        set(value) {
            prefs.edit().putBoolean(MULTI_MIC, value).commit()
        }

    fun extraMicIds(): Set<String> = HashSet(prefs.getStringSet(EXTRA_MICS, emptySet()) ?: emptySet())

    fun putExtraMicIds(ids: Set<String>) {
        prefs.edit().putStringSet(EXTRA_MICS, HashSet(ids)).commit()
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

    /** Camera picture unless Settings asks for a copy of the phone. */
    var pictureChoice: String
        get() = canonicalPictureChoice(prefs.getString(PICTURE, defaultPictureChoice()))
        set(value) {
            prefs.edit().putString(PICTURE, canonicalPictureChoice(value)).commit()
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

    var fileBase: String
        get() = sanitizeBase(prefs.getString(FILE_BASE, DEFAULT_BASE))
        set(value) {
            prefs.edit().putString(FILE_BASE, sanitizeBase(value)).commit()
        }

    /** 0 means the split setting is off. */
    var splitGigabytes: Double
        get() = (prefs.getString(SPLIT, "0") ?: "0").toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
        set(value) {
            prefs.edit().putString(SPLIT, value.coerceAtLeast(0.0).toString()).commit()
        }

    var videoCodec: String
        get() = when (prefs.getString(VIDEO_CODEC, "h264")) {
            "hevc" -> "hevc"
            "av1" -> "av1"
            else -> "h264"
        }
        set(value) {
            val codec = when (value) {
                "hevc" -> "hevc"
                "av1" -> "av1"
                else -> "h264"
            }
            prefs.edit().putString(VIDEO_CODEC, codec).commit()
        }

    var videoBitrateMode: String
        get() = when (prefs.getString(BITRATE_MODE, "auto")) {
            "half", "double", "quad", "custom" -> prefs.getString(BITRATE_MODE, "auto") ?: "auto"
            else -> "auto"
        }
        set(value) {
            val mode = when (value) {
                "half", "double", "quad", "custom" -> value
                else -> "auto"
            }
            prefs.edit().putString(BITRATE_MODE, mode).commit()
        }

    var videoBitrateMbps: Double
        get() = (prefs.getString(BITRATE_MBPS, "8") ?: "8").toDoubleOrNull()?.coerceAtLeast(0.1) ?: 8.0
        set(value) {
            prefs.edit().putString(BITRATE_MBPS, value.coerceAtLeast(0.1).toString()).commit()
        }

    var rateControl: String
        get() = when (prefs.getString(RATE, "vbr")) {
            "cbr" -> "cbr"
            "cq" -> "cq"
            else -> "vbr"
        }
        set(value) {
            val mode = when (value) {
                "cbr" -> "cbr"
                "cq" -> "cq"
                else -> "vbr"
            }
            prefs.edit().putString(RATE, mode).commit()
        }

    /** 0 is Auto. Otherwise kilobits per second. */
    var audioBitrateKbps: Int
        get() = prefs.getInt(AUDIO_KBPS, 0).let { if (it in 64..256 || it == 0) it else 0 }
        set(value) {
            val kbps = if (value in 64..256) value else 0
            prefs.edit().putInt(AUDIO_KBPS, kbps).commit()
        }

    var gpsInVideo: Boolean
        get() = prefs.getBoolean(GPS, false)
        set(value) {
            prefs.edit().putBoolean(GPS, value).commit()
        }

    /** Off, only the colourised movie is written. The recorder reads this when a thermal stretch starts. */
    var rawTemperatures: Boolean
        get() = prefs.getBoolean(RAW_TEMPERATURES, false)
        set(value) {
            prefs.edit().putBoolean(RAW_TEMPERATURES, value).commit()
        }

    /** Missing key follows the old landscape lock: off meant follow the sensor. */
    var orientationMode: String
        get() {
            if (!prefs.contains(ORIENTATION)) {
                return if (prefs.getBoolean(LANDSCAPE, true)) ORI_LANDSCAPE else ORI_ANY
            }
            return canonicalOrientation(prefs.getString(ORIENTATION, ORI_LANDSCAPE))
        }
        set(value) {
            prefs.edit().putString(ORIENTATION, canonicalOrientation(value)).commit()
        }

    var takeInterrupted: Boolean
        get() = prefs.getBoolean(INTERRUPTED, false)
        set(value) {
            prefs.edit().putBoolean(INTERRUPTED, value).commit()
        }

    fun refreshMemory(version: String, build: String) {
        val storedVersion = prefs.getString(MEM_VERSION, "") ?: ""
        val storedBuild = prefs.getString(MEM_BUILD, "") ?: ""
        if (memoryCurrent(storedVersion, storedBuild, version, build)) return
        prefs.edit()
            .putStringSet(MISSES, emptySet())
            .putStringSet(PADDING, emptySet())
            .putString(MEM_VERSION, version)
            .putString(MEM_BUILD, build)
            .commit()
    }

    fun misses(): Set<String> = HashSet(prefs.getStringSet(MISSES, emptySet()) ?: emptySet())

    fun rememberMiss(cameraId: String, width: Int, height: Int) {
        val next = HashSet(misses())
        next.add(missKey(cameraId, width, height))
        prefs.edit().putStringSet(MISSES, next).commit()
    }

    fun paddingEncoders(): Set<String> = HashSet(prefs.getStringSet(PADDING, emptySet()) ?: emptySet())

    fun rememberPadding(encoder: String) {
        if (encoder.isBlank()) return
        val next = HashSet(paddingEncoders())
        next.add(encoder)
        prefs.edit().putStringSet(PADDING, next).commit()
    }

    fun openPartUris(): Set<String> = HashSet(prefs.getStringSet(OPEN_URIS, emptySet()) ?: emptySet())

    fun rememberOpenPart(uri: String) {
        val next = HashSet(openPartUris())
        next.add(uri)
        prefs.edit().putStringSet(OPEN_URIS, next).commit()
    }

    fun clearOpenParts() {
        prefs.edit().putStringSet(OPEN_URIS, emptySet()).commit()
    }

    private companion object {
        const val NAME = "session"
        const val LANDSCAPE = "landscape_lock"
        const val FRONT = "prefer_front"
        const val REAR = "rear_intrinsic"
        const val ADVANCED = "advanced_cameras"
        const val CAMERA_PICK = "camera_pick"
        const val REAR_ONE = "rear_lenses_as_one"
        const val SELECTED_ID = "selected_camera_id"
        const val FRONT_ZOOM = "front_zoom"
        const val BACK_ZOOM = "back_zoom"
        const val AUDIO = "record_audio"
        const val MOVIE_MIC = "movie_mic"
        const val MULTI_MIC = "multi_mic"
        const val EXTRA_MICS = "extra_mics"
        const val VOLUME_BUMP = "volume_bump"
        const val BLANK = "blank_preview"
        const val PREVIEW_CAP = "cap_preview_to_display"
        const val PICTURE = "picture_choice"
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
        const val FILE_BASE = "file_base"
        const val SPLIT = "split_gb"
        const val VIDEO_CODEC = "video_codec"
        const val BITRATE_MODE = "video_bitrate_mode"
        const val BITRATE_MBPS = "video_bitrate_mbps"
        const val RATE = "rate_control"
        const val AUDIO_KBPS = "audio_bitrate_kbps"
        const val GPS = "gps_in_video"
        const val RAW_TEMPERATURES = "raw_temperatures"
        const val ORIENTATION = "orientation_mode"
        const val MISSES = "camerax_misses"
        const val PADDING = "padding_encoders"
        const val MEM_VERSION = "memory_version"
        const val MEM_BUILD = "memory_build"
        const val INTERRUPTED = "take_interrupted"
        const val OPEN_URIS = "open_part_uris"
    }
}
