package com.davidlang.cameracast

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder

/** Inputs AudioManager reports. The built-in mic is marked so the chirp search can stay on it. */
fun inputMics(context: Context): List<MicInput> {
    val manager = context.applicationContext.getSystemService(AudioManager::class.java) ?: return emptyList()
    val devices = try {
        manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
    } catch (_: Exception) {
        return emptyList()
    }
    val raw = devices.map { device ->
        val product = device.productName?.toString()?.trim().orEmpty()
        val label = if (product.isEmpty()) micTypeLabel(device.type) else product
        MicInput(
            id = device.id.toString(),
            label = label,
            builtin = device.type == AudioDeviceInfo.TYPE_BUILTIN_MIC,
            usb = false,
        )
    }
    val counts = raw.groupingBy { it.label }.eachCount()
    return raw.map { input ->
        if ((counts[input.label] ?: 0) > 1) input.copy(label = input.label + " " + input.id) else input
    }
}

fun micTypeLabel(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> S("Phone microphone")
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> S("Wired headset")
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> S("USB microphone")
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> S("Bluetooth microphone")
    else -> S("Microphone")
}

/** [deviceId] 0 is today's route: AudioSource.MIC with no preferred device. */
fun openMonoRecord(context: Context, deviceId: Int): AudioRecord? {
    val min = AudioRecord.getMinBufferSize(
        Chirp.SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    )
    val size = maxOf(min, 8192)
    if (size <= 0) return null
    val record = try {
        if (deviceId == 0) {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                Chirp.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                size,
            )
        } else {
            val built = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(Chirp.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(size)
                .build()
            val device = inputDevice(context, deviceId)
            if (device == null || !built.setPreferredDevice(device)) {
                built.release()
                return null
            }
            built
        }
    } catch (_: Exception) {
        return null
    }
    if (record.state != AudioRecord.STATE_INITIALIZED) {
        record.release()
        return null
    }
    return try {
        record.startRecording()
        record
    } catch (_: Exception) {
        try {
            record.release()
        } catch (_: Exception) {
        }
        null
    }
}

private fun inputDevice(context: Context, id: Int): AudioDeviceInfo? {
    val manager = context.applicationContext.getSystemService(AudioManager::class.java) ?: return null
    return try {
        manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }
    } catch (_: Exception) {
        null
    }
}
