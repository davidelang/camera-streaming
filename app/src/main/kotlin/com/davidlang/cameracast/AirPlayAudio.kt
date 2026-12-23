package com.davidlang.cameracast

import android.content.Context
import com.henry.kite.capture.AlacEncoder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Turns movie-microphone PCM into 44.1 kHz stereo ALAC frames.
 * Record audio off feeds silence. The chirp is never mixed in.
 */
class AirPlayAudio(private val context: Context) {
    private val encoder = AlacEncoder()
    private val queue = ArrayBlockingQueue<ShortArray>(8)
    @Volatile private var running = false
    @Volatile private var microphoneOn = false
    @Volatile private var captureOwn = false
    private var capture: Thread? = null
    private var deviceId = 0
    private var rate = Chirp.SAMPLE_RATE
    private var channels = 1
    private val pending = ArrayList<Short>()
    private var resamplePos = 0.0

    fun start(microphoneOn: Boolean, movieDeviceId: Int, captureOwn: Boolean = microphoneOn) {
        if (running && this.microphoneOn == microphoneOn && deviceId == movieDeviceId && this.captureOwn == captureOwn) {
            return
        }
        stop()
        this.microphoneOn = microphoneOn
        this.captureOwn = captureOwn
        deviceId = movieDeviceId
        running = true
        if (microphoneOn && captureOwn) {
            capture = Thread({ captureLoop() }, "CameraCastAirPlayMic").also { it.start() }
        }
    }

    fun offer(frame: ShortArray, sampleRate: Int, channelCount: Int) {
        if (!running || !microphoneOn || frame.isEmpty()) return
        rate = sampleRate.coerceAtLeast(1)
        channels = channelCount.coerceIn(1, 2)
        queue.offer(frame.copyOf())
    }

    fun nextAlac(): ByteArray? {
        if (!running) return null
        val pcm = nextStereo441() ?: return null
        val out = ByteArray(AlacEncoder.MAX_FRAME_BYTES)
        val n = try {
            encoder.encode(out, pcm)
        } catch (_: Exception) {
            return null
        }
        return out.copyOf(n)
    }

    fun stop() {
        running = false
        capture?.interrupt()
        try {
            capture?.join(400)
        } catch (_: Exception) {
        }
        capture = null
        queue.clear()
        pending.clear()
        resamplePos = 0.0
    }

    private fun captureLoop() {
        val opened = openMonoRecord(context, deviceId) ?: openMonoRecord(context, 0) ?: return
        val frame = ShortArray(1024)
        while (running && microphoneOn) {
            val n = try {
                opened.read(frame, 0, frame.size)
            } catch (_: Exception) {
                break
            }
            if (n > 0) offer(frame.copyOf(n), Chirp.SAMPLE_RATE, 1)
        }
        try {
            opened.stop()
        } catch (_: Exception) {
        }
        try {
            opened.release()
        } catch (_: Exception) {
        }
    }

    private fun nextStereo441(): ByteArray? {
        val need = AlacEncoder.FRAME_SAMPLES
        val deadline = System.nanoTime() + 20_000_000L
        while (pending.size < need * 2 && System.nanoTime() < deadline) {
            if (!microphoneOn) {
                while (pending.size < need * 2) {
                    pending.add(0)
                    pending.add(0)
                }
                break
            }
            val chunk = try {
                queue.poll(8, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                return null
            }
            if (chunk != null) appendResampled(chunk)
        }
        if (pending.size < need * 2) {
            while (pending.size < need * 2) {
                pending.add(0)
                pending.add(0)
            }
        }
        val pcm = ByteArray(need * 4)
        for (i in 0 until need) {
            val left = pending.removeAt(0)
            val right = pending.removeAt(0)
            val o = i * 4
            pcm[o] = (left.toInt() and 0xff).toByte()
            pcm[o + 1] = (left.toInt() shr 8).toByte()
            pcm[o + 2] = (right.toInt() and 0xff).toByte()
            pcm[o + 3] = (right.toInt() shr 8).toByte()
        }
        return pcm
    }

    private fun appendResampled(chunk: ShortArray) {
        val step = rate.toDouble() / 44_100.0
        var i = resamplePos
        while (i < chunk.size / channels) {
            val idx = i.toInt().coerceIn(0, (chunk.size / channels) - 1)
            val sample = if (channels == 1) {
                chunk[idx]
            } else {
                ((chunk[idx * 2].toInt() + chunk[idx * 2 + 1].toInt()) / 2).toShort()
            }
            pending.add(sample)
            pending.add(sample)
            i += step
        }
        resamplePos = i - (chunk.size / channels)
        if (resamplePos < 0) resamplePos = 0.0
    }
}
