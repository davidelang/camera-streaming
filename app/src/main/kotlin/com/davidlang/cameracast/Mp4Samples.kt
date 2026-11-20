package com.davidlang.cameracast

/** Annex-B start codes become 4-byte lengths. A buffer that already has lengths is left as it is. */
fun lengthPrefixedSample(sample: ByteArray): ByteArray {
    if (sample.isEmpty() || !startsWithStartCode(sample)) return sample
    val nals = splitAnnexB(sample)
    if (nals.isEmpty()) return ByteArray(0)
    var total = 0
    for (nal in nals) total += 4 + nal.size
    val out = ByteArray(total)
    var pos = 0
    for (nal in nals) {
        writeBe32(out, pos, nal.size)
        nal.copyInto(out, pos + 4)
        pos += 4 + nal.size
    }
    return out
}

fun videoConfig(codec: String, csd0: ByteArray, csd1: ByteArray?): ByteArray {
    if (csd0.isNotEmpty() && !startsWithStartCode(csd0) && csd0[0] == 1.toByte()) return csd0
    return when (codec) {
        "hevc" -> hevcDecoderConfig(csd0, csd1)
        "av1" -> if (csd0.isNotEmpty()) csd0 else byteArrayOf(0x81.toByte(), 0, 0, 0)
        else -> avcDecoderConfig(csd0, csd1)
    }
}

fun avcDecoderConfig(csd0: ByteArray, csd1: ByteArray?): ByteArray {
    val nals = ArrayList<ByteArray>()
    nals.addAll(splitAnnexB(csd0))
    if (csd1 != null) nals.addAll(splitAnnexB(csd1))
    val sps = nals.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 7 } ?: nals.firstOrNull() ?: ByteArray(0)
    val pps = nals.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 8 } ?: csd1?.let { stripStart(it) }
    val p = pps ?: ByteArray(0)
    val s = if (sps.isEmpty()) byteArrayOf(0x67, 0x42, 0, 0x1F) else sps
    val out = ArrayList<Byte>(s.size + p.size + 11)
    out.add(1)
    out.add(if (s.size > 1) s[1] else 0x42)
    out.add(if (s.size > 2) s[2] else 0)
    out.add(if (s.size > 3) s[3] else 0x1F)
    out.add(0xFF.toByte())
    out.add(0xE1.toByte())
    out.add((s.size shr 8).toByte())
    out.add((s.size and 0xFF).toByte())
    s.forEach { out.add(it) }
    out.add(1)
    out.add((p.size shr 8).toByte())
    out.add((p.size and 0xFF).toByte())
    p.forEach { out.add(it) }
    return out.toByteArray()
}

fun hevcDecoderConfig(csd0: ByteArray, csd1: ByteArray?): ByteArray {
    val nals = ArrayList<ByteArray>()
    nals.addAll(splitAnnexB(csd0))
    if (csd1 != null) nals.addAll(splitAnnexB(csd1))
    val types = intArrayOf(32, 33, 34)
    val arrays = types.map { type ->
        nals.filter { it.isNotEmpty() && ((it[0].toInt() shr 1) and 0x3F) == type }
    }
    val header = ByteArray(22)
    header[0] = 1
    header[1] = 1
    header[12] = 120
    header[13] = 0xF0.toByte()
    header[15] = 0xFC.toByte()
    header[16] = 0xFD.toByte()
    header[17] = 0xF8.toByte()
    header[18] = 0xF8.toByte()
    header[21] = 0x0B
    var payload = header.size + 1
    for (group in arrays) {
        if (group.isEmpty()) continue
        payload += 3
        for (nal in group) payload += 2 + nal.size
    }
    val out = ByteArray(payload)
    header.copyInto(out)
    var pos = header.size
    var count = 0
    for (group in arrays) if (group.isNotEmpty()) count++
    out[pos++] = count.toByte()
    for ((index, group) in arrays.withIndex()) {
        if (group.isEmpty()) continue
        out[pos++] = (0x80 or types[index]).toByte()
        out[pos++] = (group.size shr 8).toByte()
        out[pos++] = (group.size and 0xFF).toByte()
        for (nal in group) {
            out[pos++] = (nal.size shr 8).toByte()
            out[pos++] = (nal.size and 0xFF).toByte()
            nal.copyInto(out, pos)
            pos += nal.size
        }
    }
    return out
}

fun aacAudioSpecificConfig(sampleRate: Int, channels: Int): ByteArray {
    val freqIndex = when (sampleRate) {
        96000 -> 0
        88200 -> 1
        64000 -> 2
        48000 -> 3
        44100 -> 4
        32000 -> 5
        24000 -> 6
        22050 -> 7
        16000 -> 8
        12000 -> 9
        11025 -> 10
        8000 -> 11
        else -> 3
    }
    val ch = channels.coerceIn(1, 2)
    val bits = (2 shl 11) or (freqIndex shl 7) or (ch shl 3)
    return byteArrayOf((bits shr 8).toByte(), (bits and 0xFF).toByte())
}

internal fun startsWithStartCode(sample: ByteArray): Boolean {
    if (sample.size >= 4 && sample[0] == 0.toByte() && sample[1] == 0.toByte() &&
        sample[2] == 0.toByte() && sample[3] == 1.toByte()
    ) {
        return true
    }
    return sample.size >= 3 && sample[0] == 0.toByte() && sample[1] == 0.toByte() && sample[2] == 1.toByte()
}

internal fun splitAnnexB(sample: ByteArray): List<ByteArray> {
    if (sample.isEmpty()) return emptyList()
    if (!startsWithStartCode(sample)) return listOf(sample)
    val starts = ArrayList<Int>()
    var i = 0
    while (i < sample.size - 2) {
        if (sample[i] == 0.toByte() && sample[i + 1] == 0.toByte()) {
            if (i + 3 < sample.size && sample[i + 2] == 0.toByte() && sample[i + 3] == 1.toByte()) {
                starts.add(i + 4)
                i += 4
                continue
            }
            if (sample[i + 2] == 1.toByte()) {
                starts.add(i + 3)
                i += 3
                continue
            }
        }
        i++
    }
    if (starts.isEmpty()) return listOf(stripStart(sample))
    val out = ArrayList<ByteArray>()
    for (index in starts.indices) {
        val from = starts[index]
        val to = if (index + 1 < starts.size) {
            var end = starts[index + 1]
            if (end >= 4 && sample[end - 4] == 0.toByte() && sample[end - 3] == 0.toByte() &&
                sample[end - 2] == 0.toByte() && sample[end - 1] == 1.toByte()
            ) {
                end -= 4
            } else if (end >= 3 && sample[end - 3] == 0.toByte() && sample[end - 2] == 0.toByte() &&
                sample[end - 1] == 1.toByte()
            ) {
                end -= 3
            }
            end
        } else {
            sample.size
        }
        if (to > from) out.add(sample.copyOfRange(from, to))
    }
    return out
}

private fun stripStart(sample: ByteArray): ByteArray {
    if (sample.size >= 4 && sample[0] == 0.toByte() && sample[1] == 0.toByte() &&
        sample[2] == 0.toByte() && sample[3] == 1.toByte()
    ) {
        return sample.copyOfRange(4, sample.size)
    }
    if (sample.size >= 3 && sample[0] == 0.toByte() && sample[1] == 0.toByte() && sample[2] == 1.toByte()) {
        return sample.copyOfRange(3, sample.size)
    }
    return sample
}

internal fun writeBe32(out: ByteArray, pos: Int, value: Int) {
    out[pos] = (value ushr 24).toByte()
    out[pos + 1] = (value ushr 16).toByte()
    out[pos + 2] = (value ushr 8).toByte()
    out[pos + 3] = value.toByte()
}
