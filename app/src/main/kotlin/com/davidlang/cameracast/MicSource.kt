package com.davidlang.cameracast

sealed class MicEvent {
    data object Fallback : MicEvent()
    data class Skipped(val label: String) : MicEvent()
    data class Ended(val label: String) : MicEvent()
}

/** Empty means today's default: the built-in mic, or USB audio when that camera's audio is open. */
const val MIC_DEFAULT = ""

/** The open USB camera's own audio, even when AudioManager does not list it. */
const val MIC_USB = "usb"

data class MicInput(
    val id: String,
    val label: String,
    val builtin: Boolean = false,
    val usb: Boolean = false,
)

data class MovieMic(
    val id: String,
    val deviceId: Int,
    val usb: Boolean,
    val builtin: Boolean,
    val chirpInTrack: Boolean,
    val fallback: Boolean,
)

data class ExtraMic(
    val id: String,
    val label: String,
    val deviceId: Int,
    val usb: Boolean,
)

data class AudioRoute(
    val mic: Boolean,
    val usbAudio: Boolean,
    val chirpInTrack: Boolean,
    val deviceId: Int,
    val fallback: Boolean,
    val extras: List<ExtraMic>,
    val skipped: List<String>,
    val usesPhoneMic: Boolean,
)

/** Every reported input, plus the USB camera's audio when that camera is open. */
fun micChoices(inputs: List<MicInput>, usbOpen: Boolean, usbLabel: String): List<MicInput> {
    if (!usbOpen || inputs.any { it.id == MIC_USB }) return inputs
    return inputs + MicInput(MIC_USB, usbLabel, builtin = false, usb = true)
}

/**
 * [explicit] empty keeps today's default. A source [canOpen] rejects is the built-in mic,
 * and [MovieMic.fallback] is set so the status can say so.
 */
fun resolveMovieMic(
    explicit: String,
    usbAudioOpen: Boolean,
    inputs: List<MicInput>,
    canOpen: (MicInput) -> Boolean = { true },
): MovieMic {
    if (explicit.isBlank()) {
        if (usbAudioOpen) return usbMovie()
        return builtinMovie(inputs, fallback = false)
    }
    if (explicit == MIC_USB) {
        if (usbAudioOpen) return usbMovie()
        return builtinMovie(inputs, fallback = true)
    }
    val input = inputs.find { it.id == explicit }
    if (input != null && canOpen(input)) {
        val deviceId = input.id.toIntOrNull() ?: 0
        return MovieMic(
            id = input.id,
            deviceId = deviceId,
            usb = false,
            builtin = input.builtin,
            chirpInTrack = input.builtin,
            fallback = false,
        )
    }
    return builtinMovie(inputs, fallback = true)
}

fun extraMicIds(multiMic: Boolean, recordAudio: Boolean, chosen: List<String>, movieId: String): List<String> {
    if (!multiMic || !recordAudio) return emptyList()
    val out = ArrayList<String>()
    for (id in chosen) {
        if (id.isBlank() || id == movieId || id in out) continue
        out.add(id)
    }
    return out
}

/**
 * [recordSetting] off keeps a silent movie track and writes no extra files.
 * A denied phone microphone ([phoneMicAllowed] false) does not open a phone source.
 */
fun routeAudio(
    recordSetting: Boolean,
    phoneMicAllowed: Boolean,
    explicit: String,
    multiMic: Boolean,
    extraIds: List<String>,
    usbAudioOpen: Boolean,
    inputs: List<MicInput>,
    usbLabel: String,
): AudioRoute {
    if (!recordSetting) {
        return AudioRoute(
            mic = false,
            usbAudio = false,
            chirpInTrack = true,
            deviceId = 0,
            fallback = false,
            extras = emptyList(),
            skipped = emptyList(),
            usesPhoneMic = false,
        )
    }
    val decision = resolveMovieMic(explicit, usbAudioOpen, inputs)
    val phoneMovie = !decision.usb
    val denied = phoneMovie && !phoneMicAllowed
    val usb = decision.usb && usbAudioOpen && !denied
    val mic = phoneMovie && phoneMicAllowed
    val movieId = movieSourceId(if (usb) decision else decision.copy(usb = false), inputs)
    val wanted = extraMicIds(multiMic, true, extraIds, movieId)
    val extras = ArrayList<ExtraMic>()
    val skipped = ArrayList<String>()
    for (id in wanted) {
        if (id == MIC_USB) {
            if (usbAudioOpen) extras.add(ExtraMic(MIC_USB, usbLabel, 0, usb = true))
            else skipped.add(usbLabel)
            continue
        }
        val input = inputs.find { it.id == id }
        if (input == null) {
            skipped.add(id)
            continue
        }
        if (!phoneMicAllowed) {
            skipped.add(input.label)
            continue
        }
        val deviceId = input.id.toIntOrNull() ?: 0
        extras.add(ExtraMic(input.id, input.label, deviceId, usb = false))
    }
    return AudioRoute(
        mic = mic && !usb,
        usbAudio = usb,
        chirpInTrack = if (usb) false else if (mic) decision.chirpInTrack else true,
        deviceId = if (mic && !usb) decision.deviceId else 0,
        fallback = decision.fallback && mic,
        extras = extras,
        skipped = skipped,
        usesPhoneMic = (mic && !usb) || extras.any { !it.usb },
    )
}

/** 48 kHz mono. Stereo is averaged. Any other rate is nearest-neighbour mapped onto 48 kHz. */
fun toMono48k(frame: ShortArray, channels: Int, rate: Int): ShortArray {
    val ch = channels.coerceAtLeast(1)
    val frames = frame.size / ch
    if (frames <= 0) return ShortArray(0)
    val mono = ShortArray(frames) { index ->
        var sum = 0
        for (c in 0 until ch) sum += frame[index * ch + c].toInt()
        (sum / ch).toShort()
    }
    val srcRate = rate.coerceAtLeast(1)
    if (srcRate == Chirp.SAMPLE_RATE) return mono
    val outLen = (mono.size.toLong() * Chirp.SAMPLE_RATE / srcRate).toInt().coerceAtLeast(1)
    return ShortArray(outLen) { index ->
        val src = (index.toLong() * srcRate / Chirp.SAMPLE_RATE).toInt().coerceIn(0, mono.lastIndex)
        mono[src]
    }
}

fun pcmWavHeader(dataBytes: Int): ByteArray {
    val data = dataBytes.coerceAtLeast(0)
    val out = ByteArray(44)
    writeAscii(out, 0, "RIFF")
    writeLe32(out, 4, 36 + data)
    writeAscii(out, 8, "WAVE")
    writeAscii(out, 12, "fmt ")
    writeLe32(out, 16, 16)
    writeLe16(out, 20, 1)
    writeLe16(out, 22, 1)
    writeLe32(out, 24, Chirp.SAMPLE_RATE)
    writeLe32(out, 28, Chirp.SAMPLE_RATE * 2)
    writeLe16(out, 32, 2)
    writeLe16(out, 34, 16)
    writeAscii(out, 36, "data")
    writeLe32(out, 40, data)
    return out
}

fun silenceSampleCount(pauseUs: Long): Int {
    if (pauseUs <= 0L) return 0
    val samples = pauseUs * Chirp.SAMPLE_RATE / 1_000_000L
    return samples.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

private fun usbMovie() = MovieMic(MIC_USB, 0, usb = true, builtin = false, chirpInTrack = false, fallback = false)

private fun builtinMovie(inputs: List<MicInput>, fallback: Boolean): MovieMic {
    val builtin = inputs.firstOrNull { it.builtin }
    return MovieMic(
        id = builtin?.id ?: "builtin",
        deviceId = 0,
        usb = false,
        builtin = true,
        chirpInTrack = true,
        fallback = fallback,
    )
}

private fun movieSourceId(decision: MovieMic, inputs: List<MicInput>): String {
    if (decision.usb) return MIC_USB
    if (decision.deviceId != 0) return decision.deviceId.toString()
    if (decision.builtin || decision.fallback) {
        return inputs.firstOrNull { it.builtin }?.id ?: decision.id
    }
    return decision.id
}

private fun writeAscii(out: ByteArray, pos: Int, text: String) {
    val bytes = text.encodeToByteArray()
    for (i in bytes.indices) out[pos + i] = bytes[i]
}

private fun writeLe16(out: ByteArray, pos: Int, value: Int) {
    out[pos] = (value and 0xFF).toByte()
    out[pos + 1] = (value shr 8).toByte()
}

private fun writeLe32(out: ByteArray, pos: Int, value: Int) {
    out[pos] = (value and 0xFF).toByte()
    out[pos + 1] = (value shr 8).toByte()
    out[pos + 2] = (value shr 16).toByte()
    out[pos + 3] = (value ushr 24).toByte()
}
