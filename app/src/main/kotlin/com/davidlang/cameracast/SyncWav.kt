package com.davidlang.cameracast

/**
 * Broadcast WAV of the chirp the app plays: 1 s of silence, the chirp, then 3 s of silence.
 * [timeReferenceSamples] is the first sample's time of day, which is one second before the chirp.
 */
fun syncWav(
    chirp: ShortArray,
    sampleRate: Int,
    timeReferenceSamples: Long,
    originationDate: String,
    originationTime: String,
): ByteArray {
    val rate = sampleRate.coerceAtLeast(1)
    val lead = rate
    val tail = rate * 3
    val total = lead + chirp.size + tail
    val dataBytes = total * 2
    val fmt = ByteArray(16)
    writeLe16(fmt, 0, 1)
    writeLe16(fmt, 2, 1)
    writeLe32(fmt, 4, rate)
    writeLe32(fmt, 8, rate * 2)
    writeLe16(fmt, 12, 2)
    writeLe16(fmt, 14, 16)
    val bext = bextChunk(originationDate, originationTime, timeReferenceSamples)
    val fmtChunk = chunk("fmt ", fmt)
    val bextBoxed = chunk("bext", bext)
    val dataHeader = ByteArray(8)
    writeFour(dataHeader, 0, "data")
    writeLe32(dataHeader, 4, dataBytes)
    val riffSize = 4 + fmtChunk.size + bextBoxed.size + dataHeader.size + dataBytes
    val out = ByteArray(8 + riffSize)
    writeFour(out, 0, "RIFF")
    writeLe32(out, 4, riffSize)
    writeFour(out, 8, "WAVE")
    var pos = 12
    fmtChunk.copyInto(out, pos)
    pos += fmtChunk.size
    bextBoxed.copyInto(out, pos)
    pos += bextBoxed.size
    dataHeader.copyInto(out, pos)
    pos += dataHeader.size
    var sample = 0
    while (sample < total) {
        val value = if (sample >= lead && sample < lead + chirp.size) chirp[sample - lead] else 0
        out[pos++] = (value.toInt() and 0xFF).toByte()
        out[pos++] = (value.toInt() shr 8).toByte()
        sample++
    }
    return out
}

private fun bextChunk(date: String, time: String, reference: Long): ByteArray {
    val body = ByteArray(602)
    ascii(body, 256, "sync", 32)
    ascii(body, 256 + 32, "sync", 32)
    ascii(body, 256 + 32 + 32, date, 10)
    ascii(body, 256 + 32 + 32 + 10, time, 8)
    val refAt = 256 + 32 + 32 + 10 + 8
    var value = reference.coerceAtLeast(0L)
    for (i in 0 until 8) {
        body[refAt + i] = (value and 0xFF).toByte()
        value = value ushr 8
    }
    body[refAt + 8] = 1
    body[refAt + 9] = 0
    return body
}

private fun ascii(dest: ByteArray, offset: Int, text: String, field: Int) {
    val bytes = text.encodeToByteArray()
    val n = minOf(bytes.size, field)
    bytes.copyInto(dest, offset, 0, n)
}

private fun chunk(id: String, body: ByteArray): ByteArray {
    val out = ByteArray(8 + body.size)
    writeFour(out, 0, id)
    writeLe32(out, 4, body.size)
    body.copyInto(out, 8)
    return out
}

private fun writeFour(out: ByteArray, pos: Int, text: String) {
    val bytes = text.encodeToByteArray()
    for (i in 0 until 4) out[pos + i] = bytes[i]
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
