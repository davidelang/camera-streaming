package com.davidlang.cameracast

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Build
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** HDMI or a presentation plays the movie microphone only while that display is showing and Record audio is on. */
fun hdmiMicrophoneOn(presentationShowing: Boolean, recordAudio: Boolean): Boolean =
    presentationShowing && recordAudio

enum class HdmiMicMode { Silent, HoldForTake, TakeTap, UsbPreview, PreviewCapture }

data class HdmiMicPlan(
    val mode: HdmiMicMode,
    val rate: Int,
    val channels: Int,
)

/** Opening a take owns the microphone. HDMI does not treat that window as preview. */
fun hdmiOpeningTakeHoldsMic(openingTake: Boolean, takeAssigned: Boolean): Boolean =
    openingTake && !takeAssigned

fun hdmiTakeHoldsMic(openingTake: Boolean, takeLive: Boolean, takeAssigned: Boolean): Boolean =
    openingTake || takeLive || takeAssigned

fun hdmiMovieMicId(takeHoldsMic: Boolean, storedMic: String, takeMic: String): String =
    if (takeHoldsMic) takeMic else storedMic

/** After the USB camera closes, HDMI is refreshed onto the microphone that remains. */
fun hdmiRefreshOnUsbLeave(): Boolean = true

/**
 * HDMI take-tap format. A USB leave closes the camera before the take rolls
 * onto the phone microphone, so the take can still report the USB layout.
 */
fun hdmiTakeTapFormat(usbAudioOpen: Boolean, takeRate: Int, takeChannels: Int): HdmiMicPlan {
    if (!usbAudioOpen) return HdmiMicPlan(HdmiMicMode.TakeTap, Chirp.SAMPLE_RATE, 1)
    return HdmiMicPlan(
        HdmiMicMode.TakeTap,
        takeRate.coerceAtLeast(1),
        takeChannels.coerceIn(1, 2),
    )
}

fun hdmiMicPlan(
    allowed: Boolean,
    openingTake: Boolean,
    takeAssigned: Boolean,
    recording: Boolean,
    movieUsb: Boolean,
    takeRate: Int,
    takeChannels: Int,
    usbRate: Int,
    usbChannels: Int,
): HdmiMicPlan {
    if (!allowed) return HdmiMicPlan(HdmiMicMode.Silent, Chirp.SAMPLE_RATE, 1)
    if (hdmiOpeningTakeHoldsMic(openingTake, takeAssigned)) {
        return HdmiMicPlan(
            HdmiMicMode.HoldForTake,
            takeRate.coerceAtLeast(1),
            takeChannels.coerceIn(1, 2),
        )
    }
    if (takeAssigned && recording) {
        return HdmiMicPlan(
            HdmiMicMode.TakeTap,
            takeRate.coerceAtLeast(1),
            takeChannels.coerceIn(1, 2),
        )
    }
    if (movieUsb) {
        return HdmiMicPlan(
            HdmiMicMode.UsbPreview,
            usbRate.coerceAtLeast(1),
            usbChannels.coerceIn(1, 2),
        )
    }
    return HdmiMicPlan(HdmiMicMode.PreviewCapture, Chirp.SAMPLE_RATE, 1)
}

/**
 * Plays the movie microphone on the HDMI or presentation audio output.
 * Extra microphone files are not sent here. The chirp stays on the phone speaker.
 */
class HdmiMicPlayer(private val context: Context) {
    private val lock = Any()
    private val startStop = Any()
    private val queue = ArrayBlockingQueue<PcmChunk>(8)
    private var playThread: Thread? = null
    private var captureThread: Thread? = null
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    @Volatile private var running = false
    @Volatile private var tapMode = false
    private var deviceId = 0
    private var usb = false
    private var rate = Chirp.SAMPLE_RATE
    private var channels = 1

    fun start(movieDeviceId: Int, usbMovie: Boolean, sampleRate: Int, channelCount: Int, tap: Boolean) {
        val nextRate = sampleRate.coerceAtLeast(1)
        val nextChannels = channelCount.coerceIn(1, 2)
        synchronized(startStop) {
            synchronized(lock) {
                if (running && deviceId == movieDeviceId && usb == usbMovie &&
                    rate == nextRate && channels == nextChannels && tapMode == tap
                ) {
                    return
                }
            }
            stopLocked()
            synchronized(lock) {
                deviceId = movieDeviceId
                usb = usbMovie
                rate = nextRate
                channels = nextChannels
                tapMode = tap
                running = true
                queue.clear()
                playThread = Thread({ playLoop() }, "CameraCastHdmiPlay").also { it.start() }
                if (!tap && !usb) {
                    captureThread = Thread({ captureLoop() }, "CameraCastHdmiMic").also { it.start() }
                }
            }
        }
    }

    fun offer(frame: ShortArray, sampleRate: Int, channelCount: Int) {
        synchronized(lock) {
            if (!running || frame.isEmpty()) return
            if (sampleRate != rate || channelCount.coerceIn(1, 2) != channels) return
            queue.offer(PcmChunk(frame.copyOf(), sampleRate, channelCount.coerceIn(1, 2)))
        }
    }

    fun stop() {
        synchronized(startStop) {
            stopLocked()
        }
    }

    private fun stopLocked() {
        val mic: AudioRecord?
        val capture: Thread?
        val play: Thread?
        synchronized(lock) {
            running = false
            tapMode = false
            mic = record
            record = null
            capture = captureThread
            play = playThread
            captureThread = null
            playThread = null
        }
        try {
            mic?.stop()
        } catch (_: Exception) {
        }
        try {
            mic?.release()
        } catch (_: Exception) {
        }
        capture?.interrupt()
        play?.interrupt()
        try {
            capture?.join(400)
        } catch (_: Exception) {
        }
        try {
            play?.join(400)
        } catch (_: Exception) {
        }
        synchronized(lock) {
            releaseTrack()
            queue.clear()
        }
    }

    private fun captureLoop() {
        val id = synchronized(lock) { deviceId }
        val opened = openMonoRecord(context, id) ?: openMonoRecord(context, 0) ?: return
        synchronized(lock) {
            if (!running || tapMode) {
                try {
                    opened.release()
                } catch (_: Exception) {
                }
                return
            }
            record = opened
        }
        val frame = ShortArray(1024)
        while (running && !tapMode) {
            val n = try {
                opened.read(frame, 0, frame.size)
            } catch (_: Exception) {
                break
            }
            if (n <= 0) continue
            offer(frame.copyOf(n), Chirp.SAMPLE_RATE, 1)
        }
    }

    private fun playLoop() {
        while (running) {
            val chunk = try {
                queue.poll(50, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            } ?: continue
            val out = ensureTrack(chunk.rate, chunk.channels) ?: continue
            try {
                out.write(chunk.pcm, 0, chunk.pcm.size)
            } catch (_: Exception) {
            }
        }
    }

    private fun ensureTrack(sampleRate: Int, channelCount: Int): AudioTrack? {
        val current = track
        if (current != null && current.playState == AudioTrack.PLAYSTATE_PLAYING) return current
        releaseTrack()
        val mask = if (channelCount >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val min = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val bytes = maxOf(min, 8192)
        if (bytes <= 0) return null
        val built = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(mask)
                        .build(),
                )
                .setBufferSizeInBytes(bytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            return null
        }
        val hdmi = hdmiOutput()
        if (hdmi != null) {
            try {
                built.setPreferredDevice(hdmi)
            } catch (_: Exception) {
            }
        }
        try {
            built.play()
        } catch (_: Exception) {
            built.release()
            return null
        }
        track = built
        return built
    }

    private fun hdmiOutput(): AudioDeviceInfo? {
        val manager = context.getSystemService(AudioManager::class.java) ?: return null
        val devices = try {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        } catch (_: Exception) {
            return null
        }
        return devices.firstOrNull { device ->
            device.type == AudioDeviceInfo.TYPE_HDMI ||
                device.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                (Build.VERSION.SDK_INT >= 31 && device.type == AudioDeviceInfo.TYPE_HDMI_EARC)
        }
    }

    private fun releaseTrack() {
        val current = track
        track = null
        if (current == null) return
        try {
            current.pause()
            current.flush()
            current.release()
        } catch (_: Exception) {
        }
    }

    private data class PcmChunk(val pcm: ShortArray, val rate: Int, val channels: Int)
}
