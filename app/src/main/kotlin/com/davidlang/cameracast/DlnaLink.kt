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
    private val sessionLock = Any()
    private val soapLock = Any()
    private var video: AirPlayVideo? = null
    private var audio: DlnaAudio? = null
    private var server: DlnaStreamServer? = null
    @Volatile private var control: DlnaControl? = null
    private var muxer = MpegTsMuxer()
    private var feed: Job? = null
    private var connectJob: Job? = null
    @Volatile private var generation = 0
    @Volatile private var currentRendererId = ""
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
        haltSession(renderer.id)
        val gen = generation
        connectJob = scope.launch {
            var http: DlnaStreamServer? = null
            var encoder: AirPlayVideo? = null
            var sound: DlnaAudio? = null
            try {
                val startedHttp = DlnaStreamServer()
                http = startedHttp
                if (!startedHttp.start(context)) throw IllegalStateException("no stream")
                if (!claimServer(gen, startedHttp)) {
                    abandonConnect(http, encoder, sound)
                    return@launch
                }
                val size = airPlayEncodeSize(width, height)
                val startedEncoder = AirPlayVideo(size.first, size.second)
                encoder = startedEncoder
                if (!claimVideo(gen, startedEncoder)) {
                    abandonConnect(http, encoder, sound)
                    return@launch
                }
                val startedSound = DlnaAudio(context)
                sound = startedSound
                if (!claimAudio(gen, startedSound)) {
                    abandonConnect(http, encoder, sound)
                    return@launch
                }
                if (gen != generation) {
                    abandonConnect(http, encoder, sound)
                    return@launch
                }
                startedSound.start(recordAudio, movieDeviceId, captureOwn = false)
                if (!beginFeed(gen, startedEncoder, startedSound, startedHttp)) {
                    abandonConnect(http, encoder, sound)
                    return@launch
                }
                val soap = DlnaControl(renderer, dlnaWifiNetwork(context))
                if (!claimControl(gen, soap)) {
                    abandonConnect(http, encoder, sound)
                    return@launch
                }
                if (gen != generation) {
                    undoStalePlay(soap, renderer.id)
                    return@launch
                }
                val soapOk = synchronized(soapLock) {
                    soap.play(
                        startedHttp.url,
                        { gen == generation },
                        { currentRendererId },
                    )
                }
                if (gen != generation) {
                    undoStalePlay(soap, renderer.id)
                    return@launch
                }
                val fetched = waitForFetch(startedHttp, gen)
                if (gen != generation) {
                    undoStalePlay(soap, renderer.id)
                    return@launch
                }
                if (dlnaFailedPlay(soapOk, fetched)) {
                    val soapToStop: DlnaControl?
                    synchronized(sessionLock) {
                        if (gen != generation) return@launch
                        soapToStop = giveUpLocked()
                    }
                    stopSoap(soapToStop)
                    main.post { onFailed?.invoke() }
                    return@launch
                }
                synchronized(sessionLock) {
                    if (gen != generation) return@launch
                    live = true
                }
                main.post { onLive?.invoke() }
            } catch (_: Exception) {
                if (gen != generation) {
                    abandonConnect(http, encoder, sound)
                    return@launch
                }
                val soapToStop: DlnaControl?
                synchronized(sessionLock) {
                    if (gen != generation) {
                        abandonConnect(http, encoder, sound)
                        return@launch
                    }
                    soapToStop = giveUpLocked()
                }
                stopSoap(soapToStop)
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
        haltSession("")
    }

    private fun haltSession(nextRendererId: String) {
        val soapToStop: DlnaControl?
        val leavingRendererId: String
        synchronized(sessionLock) {
            leavingRendererId = currentRendererId
            generation += 1
            currentRendererId = nextRendererId
            live = false
            feed?.cancel()
            feed = null
            connectJob?.cancel()
            connectJob = null
            soapToStop = takeControlLocked()
            stopMediaLocked()
        }
        postHaltStop(soapToStop, leavingRendererId)
    }

    private fun postHaltStop(soap: DlnaControl?, leavingRendererId: String) {
        if (soap == null) return
        if (dlnaHaltWaitsOnSoap()) {
            stopPostedSoap(soap, leavingRendererId)
            return
        }
        scope.launch { stopPostedSoap(soap, leavingRendererId) }
    }

    private fun stopPostedSoap(soap: DlnaControl, leavingRendererId: String) {
        synchronized(soapLock) {
            if (!dlnaHaltMayStop(leavingRendererId, currentRendererId, control != null)) return
            try {
                soap.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun claimServer(gen: Int, http: DlnaStreamServer): Boolean {
        synchronized(sessionLock) {
            if (gen != generation) return false
            server = http
            return true
        }
    }

    private fun claimVideo(gen: Int, encoder: AirPlayVideo): Boolean {
        synchronized(sessionLock) {
            if (gen != generation) return false
            video = encoder
            return true
        }
    }

    private fun claimAudio(gen: Int, sound: DlnaAudio): Boolean {
        synchronized(sessionLock) {
            if (gen != generation) return false
            audio = sound
            return true
        }
    }

    private fun claimControl(gen: Int, soap: DlnaControl): Boolean {
        synchronized(sessionLock) {
            if (gen != generation) return false
            control = soap
            return true
        }
    }

    private fun beginFeed(
        gen: Int,
        encoder: AirPlayVideo,
        sound: DlnaAudio,
        http: DlnaStreamServer,
    ): Boolean {
        val tables: ByteArray
        synchronized(sessionLock) {
            if (gen != generation) return false
            muxer = MpegTsMuxer()
            spsPps = null
            tables = muxer.tables()
            feed = scope.launch { feedLoop(gen, encoder, sound, http) }
        }
        http.write(tables)
        return gen == generation
    }

    private fun undoStalePlay(soap: DlnaControl, staleRendererId: String) {
        synchronized(soapLock) {
            if (!dlnaStaleConnectMayStop(staleRendererId, currentRendererId)) return
            try {
                soap.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun stopSoap(soap: DlnaControl?) {
        if (soap == null) return
        synchronized(soapLock) {
            try {
                soap.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun giveUpLocked(): DlnaControl? {
        live = false
        currentRendererId = ""
        val soap = takeControlLocked()
        stopMediaLocked()
        return soap
    }

    private fun takeControlLocked(): DlnaControl? {
        val soap = control
        control = null
        return soap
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

    private fun abandonConnect(
        http: DlnaStreamServer?,
        encoder: AirPlayVideo?,
        sound: DlnaAudio?,
    ) {
        try {
            sound?.stop()
        } catch (_: Exception) {
        }
        try {
            encoder?.close()
        } catch (_: Exception) {
        }
        try {
            http?.stop()
        } catch (_: Exception) {
        }
    }

    private fun stopMediaLocked() {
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
