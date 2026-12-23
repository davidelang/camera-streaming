package com.davidlang.cameracast

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One DLNA stream. The phone serves MPEG-TS and the renderer fetches that URL.
 * A failed play leaves the caller free to keep recording.
 */
class DlnaLink(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var video: AirPlayVideo? = null
    private var audio: DlnaAudio? = null
    private var server: DlnaStreamServer? = null
    private var control: DlnaControl? = null
    private var muxer = MpegTsMuxer()
    private var feed: Job? = null
    private var connectJob: Job? = null
    private var generation = 0
    private var spsPps: ByteArray? = null
    @Volatile var live = false
        private set
    var onFailed: (() -> Unit)? = null
    var onLive: (() -> Unit)? = null

    fun start(
        renderer: DetectedDlna,
        width: Int,
        height: Int,
        recordAudio: Boolean,
        movieDeviceId: Int,
    ) {
        stop()
        val gen = generation
        connectJob = scope.launch {
            try {
                val http = DlnaStreamServer()
                if (!http.start()) throw IllegalStateException("no stream")
                server = http
                val size = airPlayEncodeSize(width, height)
                val encoder = AirPlayVideo(size.first, size.second)
                video = encoder
                val sound = DlnaAudio(context)
                audio = sound
                sound.start(recordAudio, movieDeviceId, captureOwn = false)
                muxer = MpegTsMuxer()
                spsPps = null
                http.write(muxer.tables())
                feed = scope.launch { feedLoop(gen, encoder, sound, http) }
                val soap = DlnaControl(renderer)
                control = soap
                val soapOk = soap.play(http.url)
                val fetched = waitForFetch(http, gen)
                if (gen != generation) return@launch
                if (dlnaFailedPlay(soapOk, fetched)) {
                    live = false
                    stopLocked()
                    main.post { onFailed?.invoke() }
                    return@launch
                }
                live = true
                main.post { onLive?.invoke() }
            } catch (_: Exception) {
                if (gen != generation) return@launch
                live = false
                stopLocked()
                main.post { onFailed?.invoke() }
            }
        }
    }

    fun offer(bitmap: Bitmap) {
        video?.offer(bitmap)
    }

    fun offerPcm(frame: ShortArray, sampleRate: Int, channelCount: Int) {
        audio?.offer(frame, sampleRate, channelCount)
    }

    fun setMicrophone(on: Boolean, movieDeviceId: Int, captureOwn: Boolean) {
        audio?.start(on, movieDeviceId, captureOwn)
    }

    fun streamUrl(): String = server?.url.orEmpty()

    fun stop() {
        generation += 1
        live = false
        feed?.cancel()
        feed = null
        connectJob?.cancel()
        connectJob = null
        stopLocked()
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private suspend fun waitForFetch(http: DlnaStreamServer, gen: Int): Boolean {
        val deadline = System.currentTimeMillis() + 8_000L
        while (isActiveSafe() && gen == generation && System.currentTimeMillis() < deadline) {
            if (http.fetched) return true
            delay(50)
        }
        return http.fetched
    }

    private fun isActiveSafe(): Boolean = connectJob?.isActive != false

    private suspend fun feedLoop(
        gen: Int,
        encoder: AirPlayVideo,
        sound: DlnaAudio,
        http: DlnaStreamServer,
    ) {
        while (gen == generation) {
            http.write(muxer.maybeTables())
            for (frame in encoder.drain()) {
                val annex = annexB(frame.data)
                if (frame.codecConfig) {
                    spsPps = mergeAvcParameterSets(spsPps, annex)
                    continue
                }
                val key = startsWithSps(annex) || isIdr(annex)
                val payload = if (key && spsPps != null && !startsWithSps(annex)) {
                    spsPps!! + annex
                } else {
                    annex
                }
                http.write(muxer.video(payload, frame.presentationTimeUs, key))
            }
            val aac = sound.nextAdts()
            if (aac != null) http.write(muxer.audio(aac.first, aac.second))
            delay(8)
        }
    }

    private fun stopLocked() {
        try {
            control?.stop()
        } catch (_: Exception) {
        }
        control = null
        try {
            audio?.stop()
        } catch (_: Exception) {
        }
        audio = null
        try {
            video?.close()
        } catch (_: Exception) {
        }
        video = null
        try {
            server?.stop()
        } catch (_: Exception) {
        }
        server = null
        spsPps = null
    }
}

internal fun mergeAvcParameterSets(existing: ByteArray?, incoming: ByteArray): ByteArray {
    var sps: ByteArray? = null
    var pps: ByteArray? = null
    fun take(data: ByteArray) {
        for (nal in annexBNals(data)) {
            if (nal.isEmpty()) continue
            when (nal[0].toInt() and 0x1F) {
                7 -> sps = nal
                8 -> pps = nal
            }
        }
    }
    if (existing != null) take(existing)
    take(incoming)
    if (sps == null && pps == null) {
        return if (existing == null || existing.isEmpty()) incoming else existing + incoming
    }
    val out = java.io.ByteArrayOutputStream()
    sps?.let {
        out.write(byteArrayOf(0, 0, 0, 1))
        out.write(it)
    }
    pps?.let {
        out.write(byteArrayOf(0, 0, 0, 1))
        out.write(it)
    }
    return out.toByteArray()
}

internal fun annexBNals(annex: ByteArray): List<ByteArray> {
    val starts = ArrayList<Int>()
    var i = 0
    while (i + 3 < annex.size) {
        if (annex[i] == 0.toByte() && annex[i + 1] == 0.toByte() && annex[i + 2] == 1.toByte()) {
            starts.add(i + 3)
            i += 3
        } else if (i + 4 <= annex.size && annex[i] == 0.toByte() && annex[i + 1] == 0.toByte() &&
            annex[i + 2] == 0.toByte() && annex[i + 3] == 1.toByte()
        ) {
            starts.add(i + 4)
            i += 4
        } else {
            i++
        }
    }
    if (starts.isEmpty()) return listOf(annex)
    val out = ArrayList<ByteArray>()
    for (n in starts.indices) {
        val from = starts[n]
        val to = if (n + 1 < starts.size) {
            var end = starts[n + 1]
            if (end >= 4 && annex[end - 4] == 0.toByte() && annex[end - 3] == 0.toByte() &&
                annex[end - 2] == 0.toByte() && annex[end - 1] == 1.toByte()
            ) {
                end -= 4
            } else if (end >= 3 && annex[end - 3] == 0.toByte() && annex[end - 2] == 0.toByte() &&
                annex[end - 1] == 1.toByte()
            ) {
                end -= 3
            }
            end
        } else {
            annex.size
        }
        if (to > from) out.add(annex.copyOfRange(from, to))
    }
    return out
}

internal fun isIdr(annex: ByteArray): Boolean {
    var i = 0
    while (i + 4 < annex.size) {
        if (annex[i] == 0.toByte() && annex[i + 1] == 0.toByte() &&
            (annex[i + 2] == 1.toByte() || (annex[i + 2] == 0.toByte() && annex[i + 3] == 1.toByte()))
        ) {
            val nal = if (annex[i + 2] == 1.toByte()) i + 3 else i + 4
            if (nal < annex.size && (annex[nal].toInt() and 0x1F) == 5) return true
            i = nal
        } else {
            i++
        }
    }
    return false
}
