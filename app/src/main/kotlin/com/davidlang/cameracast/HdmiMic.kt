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

/**
 * Plays the movie microphone on the HDMI or presentation audio output.
 * Extra microphone files are not sent here. The chirp stays on the phone speaker.
 */
class HdmiMicPlayer(private val context: Context) {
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
        if (running && deviceId == movieDeviceId && usb == usbMovie &&
            rate == nextRate && channels == nextChannels && tapMode == tap
        ) {
            return
        }
        stop()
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

    fun offer(frame: ShortArray, sampleRate: Int, channelCount: Int) {
        if (!running || frame.isEmpty()) return
        if (sampleRate != rate || channelCount.coerceIn(1, 2) != channels) return
        queue.offer(PcmChunk(frame.copyOf(), sampleRate, channelCount.coerceIn(1, 2)))
    }

    fun stop() {
        running = false
        tapMode = false
        val mic = record
        record = null
        try {
            mic?.stop()
        } catch (_: Exception) {
        }
        try {
            mic?.release()
        } catch (_: Exception) {
        }
        captureThread?.interrupt()
        playThread?.interrupt()
        try {
            captureThread?.join(400)
        } catch (_: Exception) {
        }
        try {
            playThread?.join(400)
        } catch (_: Exception) {
        }
        captureThread = null
        playThread = null
        releaseTrack()
        queue.clear()
    }

    private fun captureLoop() {
        val opened = openMonoRecord(context, deviceId) ?: openMonoRecord(context, 0) ?: return
        record = opened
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
