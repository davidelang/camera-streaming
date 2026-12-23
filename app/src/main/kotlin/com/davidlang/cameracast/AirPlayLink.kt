package com.davidlang.cameracast

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.session.MirrorSession
import com.henry.kite.airplay.session.NaluRepacker
import com.henry.kite.airplay.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One AirPlay session. PIN and password prompts are asked on the main thread.
 * A failed start leaves the caller free to keep recording.
 */
class AirPlayLink(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = AirPlayStore(context)
    private var session: MirrorSession? = null
    private var video: AirPlayVideo? = null
    private var audio: AirPlayAudio? = null
    private var feed: Job? = null
    private var connectJob: Job? = null
    private var generation = 0
    @Volatile var live = false
        private set
    @Volatile var pinPhase = AirPlayPinPhase.None
        private set
    var onPin: ((String, (String?) -> Unit) -> Unit)? = null
    var onPassword: ((String, (String?) -> Unit) -> Unit)? = null
    var onFailed: (() -> Unit)? = null
    var onLive: (() -> Unit)? = null

    fun start(
        receiver: AirPlayReceiver,
        width: Int,
        height: Int,
        recordAudio: Boolean,
        movieDeviceId: Int,
    ) {
        stop()
        val gen = generation
        val size = airPlayEncodeSize(width, height)
        val mirror = MirrorSession(receiver, store, "Camera Cast")
        session = mirror
        mirror.onConnectionLost = {
            if (gen != generation) return@onConnectionLost
            live = false
            main.post { onFailed?.invoke() }
        }
        connectJob = scope.launch {
            try {
                val stream = mirror.connect(
                    width = size.first,
                    height = size.second,
                    frameRate = 30,
                    pinProvider = { askPin(receiver.name) },
                    passwordProvider = { askPassword(receiver.name) },
                    videoEnabled = true,
                ) ?: throw IllegalStateException("no stream")
                if (gen != generation) {
                    runCatching { mirror.close() }
                    return@launch
                }
                val encoder = AirPlayVideo(size.first, size.second)
                video = encoder
                val sound = AirPlayAudio(context)
                audio = sound
                sound.start(recordAudio, movieDeviceId, captureOwn = false)
                live = true
                main.post { onLive?.invoke() }
                var sentConfig = false
                mirror.audioStream?.sendPrimingPackets()
                feed = launch {
                    var lastSync = 0L
                    while (isActive && live && gen == generation) {
                        for (frame in encoder.drain()) {
                            if (frame.codecConfig) {
                                val sets = NaluRepacker.parseParameterSets(frame.data) ?: continue
                                stream.sendCodecConfig(sets, encoder.width, encoder.height, frame.presentationTimeUs)
                                sentConfig = true
                            } else if (sentConfig) {
                                stream.sendVideoFrame(frame.data, frame.presentationTimeUs)
                            }
                        }
                        val alac = sound.nextAlac()
                        if (alac != null) {
                            mirror.modernAudio?.sendDataFrame(alac)
                            mirror.audioStream?.sendAudioFrame(alac)
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastSync >= 1_000L) {
                            runCatching { mirror.modernAudio?.sendSyncPacket(lastSync == 0L) }
                            lastSync = now
                        }
                        delay(8)
                    }
                }
            } catch (_: Exception) {
                if (gen != generation) return@launch
                live = false
                stopLocked()
                main.post { onFailed?.invoke() }
            }
        }
    }

    fun offer(bitmap: Bitmap) {
        if (!live) return
        video?.offer(bitmap)
    }

    fun offerPcm(frame: ShortArray, sampleRate: Int, channelCount: Int) {
        audio?.offer(frame, sampleRate, channelCount)
    }

    fun setMicrophone(on: Boolean, movieDeviceId: Int, captureOwn: Boolean) {
        audio?.start(on, movieDeviceId, captureOwn)
    }

    fun mirroring(): Boolean = live || session?.state?.value is SessionState.Mirroring

    fun stop() {
        generation += 1
        live = false
        pinPhase = AirPlayPinPhase.None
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

    private fun stopLocked() {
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
            session?.close()
        } catch (_: Exception) {
        }
        session = null
    }

    private suspend fun askPin(name: String): String? {
        pinPhase = AirPlayPinPhase.Waiting
        val answer = awaitPrompt(name, onPin)
        pinPhase = if (answer.isNullOrEmpty()) AirPlayPinPhase.Cancelled else AirPlayPinPhase.Answered
        return answer
    }

    private suspend fun askPassword(name: String): String? = awaitPrompt(name, onPassword)

    private suspend fun awaitPrompt(
        name: String,
        prompt: ((String, (String?) -> Unit) -> Unit)?,
    ): String? {
        if (prompt == null) return null
        val deferred = kotlinx.coroutines.CompletableDeferred<String?>()
        main.post {
            prompt(name) { value -> deferred.complete(value) }
        }
        return deferred.await()
    }
}

fun airPlayReceiverId(receiver: AirPlayReceiver): String =
    "${receiver.address.hostAddress}:${receiver.port}"
