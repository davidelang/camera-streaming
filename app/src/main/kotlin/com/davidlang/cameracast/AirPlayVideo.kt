package com.davidlang.cameracast

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer

data class AirPlayEncoded(
    val data: ByteArray,
    val presentationTimeUs: Long,
    val codecConfig: Boolean,
)

/** Draws camera or phone-copy bitmaps into an H.264 encoder for AirPlay. */
class AirPlayVideo(width: Int, height: Int) {
    val width = width and 1.inv()
    val height = height and 1.inv()
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val surface: Surface
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var startedAtNs = 0L

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, this.width, this.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (_: Exception) {
            format.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        surface = codec.createInputSurface()
        codec.start()
        startedAtNs = System.nanoTime()
    }

    fun offer(bitmap: Bitmap) {
        val canvas = try {
            surface.lockCanvas(null)
        } catch (_: Exception) {
            return
        }
        try {
            canvas.drawColor(Color.BLACK)
            val src = Rect(0, 0, bitmap.width, bitmap.height)
            val dst = Rect(0, 0, width, height)
            canvas.drawBitmap(bitmap, src, dst, paint)
        } finally {
            try {
                surface.unlockCanvasAndPost(canvas)
            } catch (_: Exception) {
            }
        }
    }

    fun drain(): List<AirPlayEncoded> {
        val out = ArrayList<AirPlayEncoded>()
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = try {
                codec.dequeueOutputBuffer(info, 0)
            } catch (_: Exception) {
                break
            }
            if (index < 0) break
            val buffer: ByteBuffer? = try {
                codec.getOutputBuffer(index)
            } catch (_: Exception) {
                null
            }
            if (buffer != null && info.size > 0) {
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val bytes = ByteArray(info.size)
                buffer.get(bytes)
                val pts = if (info.presentationTimeUs > 0) {
                    info.presentationTimeUs
                } else {
                    (System.nanoTime() - startedAtNs) / 1_000L
                }
                out.add(
                    AirPlayEncoded(
                        bytes,
                        pts,
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0,
                    ),
                )
            }
            try {
                codec.releaseOutputBuffer(index, false)
            } catch (_: Exception) {
            }
        }
        return out
    }

    fun close() {
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        try {
            codec.release()
        } catch (_: Exception) {
        }
        try {
            surface.release()
        } catch (_: Exception) {
        }
    }
}

fun airPlayEncodeSize(srcW: Int, srcH: Int): Pair<Int, Int> {
    val longEdge = 1280
    val w = srcW.coerceAtLeast(2)
    val h = srcH.coerceAtLeast(2)
    val scale = if (maxOf(w, h) > longEdge) longEdge.toFloat() / maxOf(w, h) else 1f
    val outW = (w * scale).toInt().coerceAtLeast(2) and 1.inv()
    val outH = (h * scale).toInt().coerceAtLeast(2) and 1.inv()
    return outW to outH
}
