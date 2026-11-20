package com.davidlang.cameracast

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

/** Hardware encoders this phone can put in an MP4. H.264 stays available when any encoder exists. */
fun listHardwareEncoders(): List<EncoderChoice> {
    val found = ArrayList<EncoderChoice>()
    val infos = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
    } catch (_: Exception) {
        return emptyList()
    }
    for (info in infos) {
        if (!info.isEncoder) continue
        for (type in info.supportedTypes) {
            val codec = when (type.lowercase()) {
                "video/avc" -> "h264"
                "video/hevc" -> "hevc"
                "video/av01" -> "av1"
                else -> continue
            }
            val flag = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else null
            found.add(EncoderChoice(codec, info.name, hardwareEncoder(info.name, flag), type))
        }
    }
    return codecsOffered(found)
}

fun bitrateRange(codecName: String, mime: String): Pair<Int, Int> {
    val fallback = 500_000 to 80_000_000
    return try {
        val info = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { it.name == codecName } ?: return fallback
        val range = info.getCapabilitiesForType(mime).videoCapabilities?.bitrateRange ?: return fallback
        range.lower to range.upper
    } catch (_: Exception) {
        fallback
    }
}

fun encoderSupportsSize(codecName: String, mime: String, width: Int, height: Int): Boolean {
    return try {
        val info = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { it.name == codecName } ?: return true
        val video = info.getCapabilitiesForType(mime).videoCapabilities ?: return true
        video.isSizeSupported(width, height)
    } catch (_: Exception) {
        true
    }
}
