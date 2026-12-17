package com.davidlang.cameracast

import android.content.ContentValues
import android.content.Context
import android.media.AudioRecord
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * One 48 kHz mono 16-bit WAV, grown while the take runs.
 * [close] patches the sizes and publishes it, or deletes it when nothing was written.
 */
class MicWav(
    val name: String,
    private val channel: FileChannel,
    private val closeStream: () -> Unit,
    private val finish: (keep: Boolean) -> Unit,
) {
    private var samples = 0L
    private var failed = false

    init {
        try {
            channel.position(0)
            channel.write(ByteBuffer.wrap(pcmWavHeader(0)))
        } catch (_: Exception) {
            failed = true
        }
    }

    fun write(pcm: ShortArray, length: Int = pcm.size): Boolean {
        if (failed) return false
        val n = length.coerceIn(0, pcm.size)
        if (n == 0) return true
        val next = samples + n
        if (next > MAX_SAMPLES) {
            failed = true
            return false
        }
        val bytes = ByteArray(n * 2)
        var pos = 0
        for (i in 0 until n) {
            val value = pcm[i].toInt()
            bytes[pos++] = (value and 0xFF).toByte()
            bytes[pos++] = (value shr 8).toByte()
        }
        return try {
            synchronized(this) {
                channel.position(44 + samples * 2)
                val buf = ByteBuffer.wrap(bytes)
                while (buf.hasRemaining()) {
                    if (channel.write(buf) < 0) {
                        failed = true
                        return false
                    }
                }
                samples = next
            }
            true
        } catch (_: Exception) {
            failed = true
            false
        }
    }

    fun sampleCount(): Long = synchronized(this) { samples }

    fun close(keep: Boolean) {
        val written = synchronized(this) { samples }
        val retain = keep && written > 0L && !failed
        if (retain) {
            try {
                val dataBytes = (written * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val header = pcmWavHeader(dataBytes)
                synchronized(this) {
                    channel.position(0)
                    channel.write(ByteBuffer.wrap(header))
                    channel.force(true)
                }
            } catch (_: Exception) {
            }
        }
        try {
            closeStream()
        } catch (_: Exception) {
        }
        try {
            finish(retain)
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val MAX_SAMPLES = (Int.MAX_VALUE - 44) / 2
    }
}

fun openMicWav(context: Context, name: String): MicWav? {
    return try {
        if (Build.VERSION.SDK_INT >= 29) openMicWavDocument(context, name) else openMicWavFile(context, name)
    } catch (_: Exception) {
        null
    }
}

private fun openMicWavDocument(context: Context, name: String): MicWav? {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Camera Cast")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = try {
        context.contentResolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
    } catch (_: Exception) {
        null
    } ?: return null
    val pfd = try {
        context.contentResolver.openFileDescriptor(uri, "rw")
    } catch (_: Exception) {
        null
    }
    if (pfd == null) {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
        return null
    }
    val stream = FileOutputStream(pfd.fileDescriptor)
    return MicWav(name, stream.channel, {
        try {
            stream.close()
        } catch (_: Exception) {
        }
        try {
            pfd.close()
        } catch (_: Exception) {
        }
    }) { keep ->
        if (!keep) {
            try {
                context.contentResolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            return@MicWav
        }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        try {
            context.contentResolver.update(uri, done, null, null)
        } catch (_: Exception) {
        }
    }
}

private fun openMicWavFile(context: Context, name: String): MicWav? {
    val dir = moviesDir()
    if (!dir.exists() && !dir.mkdirs()) return null
    val dest = File(dir, name)
    val random = try {
        RandomAccessFile(dest, "rw")
    } catch (_: Exception) {
        return null
    }
    return MicWav(name, random.channel, { random.close() }) { keep ->
        if (!keep) {
            dest.delete()
            return@MicWav
        }
        try {
            MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf("audio/wav"), null)
        } catch (_: Exception) {
        }
    }
}

/**
 * Extra sources for one take. The movie source is not in [requests].
 * Each file shares the take clock: pause inserts silence, and a dead source ends that file.
 */
class ExtraMicRecorder(
    private val context: Context,
    private val requests: List<ExtraMic>,
    private val base: String,
    private val stamp: String,
    private val onSkip: (String) -> Unit,
    private val onEnd: (String) -> Unit,
) {
    private class Track(
        val request: ExtraMic,
        val wav: MicWav,
        val record: AudioRecord?,
        var thread: Thread? = null,
        @Volatile var closed: Boolean = false,
    )

    private val tracks = ArrayList<Track>()
    @Volatile private var running = false
    @Volatile private var held = false
    private var holdStartNs = 0L
    private var finished = false

    fun start() {
        if (running) return
        running = true
        var index = 1
        for (request in requests) {
            val name = micWavFileName(base, stamp, index)
            if (request.usb) {
                val wav = openMicWav(context, name)
                if (wav == null) {
                    onSkip(request.label)
                    continue
                }
                tracks.add(Track(request, wav, null, null))
                index += 1
                continue
            }
            val record = openMonoRecord(context, request.deviceId)
            if (record == null) {
                onSkip(request.label)
                continue
            }
            val wav = openMicWav(context, name)
            if (wav == null) {
                releaseRecord(record)
                onSkip(request.label)
                continue
            }
            val track = Track(request, wav, record, null)
            val thread = Thread({ readLoop(track) }, "CameraCastMic")
            track.thread = thread
            tracks.add(track)
            index += 1
            thread.start()
        }
    }

    fun offerUsb(frame: ShortArray, channels: Int, rate: Int) {
        if (!running || held || frame.isEmpty()) return
        val pcm = toMono48k(frame, channels, rate)
        if (pcm.isEmpty()) return
        for (track in tracks) {
            if (!track.request.usb || track.closed) continue
            if (!track.wav.write(pcm)) endTrack(track)
        }
    }

    fun hold() {
        held = true
        holdStartNs = System.nanoTime()
    }

    fun resume(pauseUs: Long) {
        writeSilence(pauseUs)
        held = false
    }

    fun endUsb() {
        for (track in tracks) {
            if (track.request.usb) endTrack(track)
        }
    }

    fun finish(): List<OtioMicFile> {
        if (finished) return emptyList()
        finished = true
        val stillHeld = held
        val elapsed = if (stillHeld) (System.nanoTime() - holdStartNs) / 1000L else 0L
        running = false
        held = false
        if (elapsed > 0L) writeSilence(elapsed)
        for (track in tracks) releaseRecord(track.record)
        joinThreads()
        val out = ArrayList<OtioMicFile>()
        for (track in tracks) {
            val samples = track.wav.sampleCount()
            track.wav.close(keep = true)
            track.closed = true
            releaseRecord(track.record)
            if (samples <= 0L) continue
            val us = samples * 1_000_000L / Chirp.SAMPLE_RATE
            out.add(OtioMicFile(track.wav.name, us, track.request.label))
        }
        tracks.clear()
        return out
    }

    fun discard() {
        if (finished) return
        finished = true
        running = false
        held = false
        for (track in tracks) releaseRecord(track.record)
        joinThreads()
        for (track in tracks) {
            track.wav.close(keep = false)
            track.closed = true
            releaseRecord(track.record)
        }
        tracks.clear()
    }

    private fun readLoop(track: Track) {
        val record = track.record ?: return
        val frame = ShortArray(1024)
        while (running && !track.closed) {
            val n = try {
                record.read(frame, 0, frame.size)
            } catch (_: Exception) {
                -1
            }
            if (!running || track.closed) return
            if (n < 0) {
                if (running) endTrack(track)
                return
            }
            if (n == 0 || held) continue
            if (!track.wav.write(frame, n)) {
                endTrack(track)
                return
            }
        }
    }

    private fun endTrack(track: Track) {
        if (track.closed) return
        track.closed = true
        if (running) onEnd(track.request.label)
        releaseRecord(track.record)
    }

    private fun writeSilence(pauseUs: Long) {
        var left = silenceSampleCount(pauseUs)
        if (left == 0) return
        val chunk = ShortArray(4800)
        while (left > 0) {
            val n = minOf(left, chunk.size)
            for (track in tracks) {
                if (track.closed) continue
                if (!track.wav.write(chunk, n)) endTrack(track)
            }
            left -= n
        }
    }

    private fun joinThreads() {
        for (track in tracks) {
            try {
                track.thread?.join(500)
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseRecord(record: AudioRecord?) {
        if (record == null) return
        try {
            record.stop()
        } catch (_: Exception) {
        }
        try {
            record.release()
        } catch (_: Exception) {
        }
    }
}
