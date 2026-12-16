package com.davidlang.cameracast

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Positional writer over the Gallery file. The fd stays open after the row is published. */
class ChannelOut(private val channel: FileChannel) : Mp4Out {
    private var at = 0L

    override fun position(): Long = at

    override fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        channel.position(at)
        var written = 0
        val buf = ByteBuffer.wrap(bytes)
        while (written < bytes.size) {
            val n = channel.write(buf)
            if (n < 0) break
            written += n
        }
        at += written
    }

    override fun seek(position: Long) {
        at = position.coerceAtLeast(0L)
    }

    fun force() {
        channel.force(true)
    }
}

class MovieFile(
    val displayName: String,
    val uri: Uri?,
    val file: File?,
    val out: ChannelOut,
    private val stream: FileOutputStream?,
    private val pfd: ParcelFileDescriptor?,
    private val random: RandomAccessFile?,
) {
    fun force() = out.force()

    fun close() {
        try {
            random?.close()
        } catch (_: Exception) {
        }
        try {
            stream?.close()
        } catch (_: Exception) {
        }
        try {
            pfd?.close()
        } catch (_: Exception) {
        }
    }
}

fun moviesDir(): File =
    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Camera Cast")

/** API 29+ MediaStore row, or a public Movies file on API 23–28. Empty only until the first byte. */
fun openMovie(context: Context, displayName: String, takenMs: Long): MovieFile? {
    return try {
        if (Build.VERSION.SDK_INT >= 29) openPending(context, displayName, takenMs) else openPublic(displayName)
    } catch (_: Exception) {
        null
    }
}

fun publishMovie(context: Context, movie: MovieFile, durationMs: Long) {
    val uri = movie.uri
    if (uri != null && Build.VERSION.SDK_INT >= 29) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
                if (durationMs > 0L) put(MediaStore.Video.Media.DURATION, durationMs)
            }
            context.contentResolver.update(uri, values, null, null)
        } catch (_: Exception) {
        }
        return
    }
    val file = movie.file ?: return
    try {
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
    } catch (_: Exception) {
    }
}

fun publishPendingUri(context: Context, uri: Uri) {
    if (Build.VERSION.SDK_INT < 29) return
    val durationMs = headerDurationMs(context, uri)
    try {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (durationMs > 0L) put(MediaStore.Video.Media.DURATION, durationMs)
        }
        context.contentResolver.update(uri, values, null, null)
    } catch (_: Exception) {
    }
}

private fun headerDurationMs(context: Context, uri: Uri): Long {
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(65536)
            val n = input.read(buf)
            if (n <= 0) 0L else movieHeaderDurationMs(if (n == buf.size) buf else buf.copyOf(n))
        } ?: 0L
    } catch (_: Exception) {
        0L
    }
}

/** A zero-length shell never received a sample. Anything written stays. */
fun abandonEmpty(context: Context, movie: MovieFile?) {
    if (movie == null) return
    if (movie.out.position() > 0L) return
    movie.close()
    val uri = movie.uri
    if (uri != null) {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }
    movie.file?.delete()
}

fun readMounts(): String = try {
    File("/proc/mounts").readText()
} catch (_: Exception) {
    ""
}

/**
 * One temperature file, appended a frame at a time. [close] publishes it, or deletes it when
 * the stretch wrote nothing.
 */
class TemperatureSink(
    val name: String,
    private val stream: OutputStream,
    private val finish: (keep: Boolean) -> Unit,
) {
    fun write(samples: ShortArray) {
        if (samples.isEmpty()) return
        stream.write(encodeTemperatures(listOf(samples)))
    }

    fun close(keep: Boolean) {
        try {
            stream.flush()
        } catch (_: Exception) {
        }
        try {
            stream.close()
        } catch (_: Exception) {
        }
        try {
            finish(keep)
        } catch (_: Exception) {
        }
    }
}

fun openTemperatureSink(context: Context, name: String): TemperatureSink? {
    if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Camera Cast")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            context.contentResolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        } catch (_: Exception) {
            null
        } ?: return null
        val stream = try {
            context.contentResolver.openOutputStream(uri)
        } catch (_: Exception) {
            null
        }
        if (stream == null) {
            try {
                context.contentResolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            return null
        }
        return TemperatureSink(name, stream) { keep ->
            if (!keep) {
                try {
                    context.contentResolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
                return@TemperatureSink
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            try {
                context.contentResolver.update(uri, done, null, null)
            } catch (_: Exception) {
            }
        }
    }
    val dir = moviesDir()
    if (!dir.exists() && !dir.mkdirs()) return null
    val dest = File(dir, name)
    val stream = try {
        FileOutputStream(dest)
    } catch (_: Exception) {
        return null
    }
    return TemperatureSink(name, stream) { keep ->
        if (!keep) {
            dest.delete()
            return@TemperatureSink
        }
        try {
            MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), null, null)
        } catch (_: Exception) {
        }
    }
}

fun writeTakeSidecars(context: Context, otioName: String, otio: String, wavName: String, wav: ByteArray) {
    if (Build.VERSION.SDK_INT >= 29) {
        writeDocument(context, otioName, "application/octet-stream", otio.toByteArray(Charsets.UTF_8))
        writeDocument(context, wavName, "audio/wav", wav)
        return
    }
    val dir = moviesDir()
    if (!dir.exists() && !dir.mkdirs()) return
    try {
        File(dir, otioName).writeText(otio, Charsets.UTF_8)
        File(dir, wavName).writeBytes(wav)
        MediaScannerConnection.scanFile(
            context,
            arrayOf(File(dir, otioName).absolutePath, File(dir, wavName).absolutePath),
            null,
            null,
        )
    } catch (_: Exception) {
    }
}

private fun openPending(context: Context, displayName: String, takenMs: Long): MovieFile? {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Camera Cast")
        put(MediaStore.Video.Media.IS_PENDING, 1)
        put(MediaStore.Video.Media.DATE_TAKEN, takenMs)
    }
    val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    val pfd = context.contentResolver.openFileDescriptor(uri, "rw") ?: return null
    val stream = FileOutputStream(pfd.fileDescriptor)
    return MovieFile(displayName, uri, null, ChannelOut(stream.channel), stream, pfd, null)
}

private fun openPublic(displayName: String): MovieFile? {
    val dir = moviesDir()
    if (!dir.exists() && !dir.mkdirs()) return null
    val dest = File(dir, displayName)
    val random = RandomAccessFile(dest, "rw")
    return MovieFile(displayName, Uri.fromFile(dest), dest, ChannelOut(random.channel), null, null, random)
}

private fun writeDocument(context: Context, name: String, mime: String, body: ByteArray) {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Camera Cast")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = try {
        context.contentResolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
    } catch (_: Exception) {
        null
    } ?: return
    try {
        context.contentResolver.openOutputStream(uri)?.use { it.write(body) }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        context.contentResolver.update(uri, done, null, null)
    } catch (_: Exception) {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }
}
