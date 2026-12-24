package com.davidlang.cameracast

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Turns movie-microphone PCM into 48 kHz stereo AAC frames.
 * Record audio off feeds silence. The chirp is never mixed in.
 */
class DlnaAudio(private val context: Context) {
    private val codecLock = Any()
    private var codec: MediaCodec? = null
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
    private var ptsUs = 0L
    private var heldPcm: ByteArray? = null

    fun start(microphoneOn: Boolean, movieDeviceId: Int, captureOwn: Boolean = microphoneOn) {
        synchronized(codecLock) {
            if (running && this.microphoneOn == microphoneOn && deviceId == movieDeviceId && this.captureOwn == captureOwn) {
                return
            }
            stopLocked()
            this.microphoneOn = microphoneOn
            this.captureOwn = captureOwn
            deviceId = movieDeviceId
            running = true
            openEncoder()
            if (microphoneOn && captureOwn) {
                capture = Thread({ captureLoop() }, "CameraCastDlnaMic").also { it.start() }
            }
        }
    }

    fun offer(frame: ShortArray, sampleRate: Int, channelCount: Int) {
        if (!running || !microphoneOn || frame.isEmpty()) return
        rate = sampleRate.coerceAtLeast(1)
        channels = channelCount.coerceIn(1, 2)
        queue.offer(frame.copyOf())
    }

    fun nextAdts(): Pair<ByteArray, Long>? {
        synchronized(codecLock) {
            if (!running) return null
            val encoder = codec ?: return null
            try {
                if (heldPcm == null) {
                    heldPcm = nextStereo48()
                }
                val pcm = heldPcm
                if (pcm != null) {
                    val inIndex = encoder.dequeueInputBuffer(8_000)
                    if (inIndex >= 0) {
                        val input = encoder.getInputBuffer(inIndex)
                        if (input != null) {
                            input.clear()
                            input.put(pcm)
                            encoder.queueInputBuffer(inIndex, 0, pcm.size, ptsUs, 0)
                            ptsUs += 1024L * 1_000_000L / SAMPLE_RATE
                            heldPcm = null
                        }
                    }
                }
                val info = MediaCodec.BufferInfo()
                val outIndex = encoder.dequeueOutputBuffer(info, 8_000)
                if (outIndex >= 0) {
                    val output = encoder.getOutputBuffer(outIndex)
                    val bytes = if (output != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    ) {
                        val raw = ByteArray(info.size)
                        output.position(info.offset)
                        output.get(raw)
                        raw
                    } else {
                        null
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if (bytes != null) {
                        return adtsFrame(bytes, SAMPLE_RATE, 2) to info.presentationTimeUs
                    }
                }
            } catch (_: Exception) {
                return null
            }
            return null
        }
    }

    fun stop() {
        synchronized(codecLock) {
            stopLocked()
        }
    }

    private fun stopLocked() {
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
        ptsUs = 0L
        heldPcm = null
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
    }

    private fun openEncoder() {
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        codec = encoder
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

    private fun nextStereo48(): ByteArray? {
        val need = 1024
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
        val step = rate.toDouble() / SAMPLE_RATE.toDouble()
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

    companion object {
        const val SAMPLE_RATE = 48_000
    }
}
