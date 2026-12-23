package com.davidlang.cameracast

/** MPEG-TS packets for one H.264 video stream and one AAC audio stream. */
internal class MpegTsMuxer {
    private var videoCc = 0
    private var audioCc = 0
    private var patCc = 0
    private var pmtCc = 0
    private var lastTablesNs = 0L

    fun tables(): ByteArray {
        lastTablesNs = System.nanoTime()
        return pat() + pmt()
    }

    fun maybeTables(): ByteArray {
        val now = System.nanoTime()
        if (now - lastTablesNs < 100_000_000L) return ByteArray(0)
        return tables()
    }

    fun video(nal: ByteArray, ptsUs: Long, key: Boolean): ByteArray {
        val annex = annexB(nal)
        return pes(0xE0, VIDEO_PID, annex, ptsUs, video = true, key = key)
    }

    fun audio(adts: ByteArray, ptsUs: Long): ByteArray =
        pes(0xC0, AUDIO_PID, adts, ptsUs, video = false, key = false)

    private fun pat(): ByteArray {
        val section = ByteArray(16)
        section[0] = 0x00
        section[1] = 0xB0.toByte()
        section[2] = 0x0D
        section[3] = 0x00
        section[4] = 0x01
        section[5] = 0xC1.toByte()
        section[6] = 0x00
        section[7] = 0x00
        section[8] = 0x00
        section[9] = 0x01
        section[10] = 0xE0.toByte()
        section[11] = 0x20
        val crc = mpegCrc(section, 12)
        writeInt(section, 12, crc)
        val cc = patCc
        patCc = (patCc + 1) and 0x0F
        return packet(0, cc, payloadStart = true, adaptationPcr = null, section)
    }

    private fun pmt(): ByteArray {
        val section = ByteArray(26)
        section[0] = 0x02
        section[1] = 0xB0.toByte()
        section[2] = 0x17
        section[3] = 0x00
        section[4] = 0x01
        section[5] = 0xC1.toByte()
        section[6] = 0x00
        section[7] = 0x00
        section[8] = (0xE0 or ((VIDEO_PID shr 8) and 0x1F)).toByte()
        section[9] = (VIDEO_PID and 0xFF).toByte()
        section[10] = 0xF0.toByte()
        section[11] = 0x00
        section[12] = 0x1B
        section[13] = (0xE0 or ((VIDEO_PID shr 8) and 0x1F)).toByte()
        section[14] = (VIDEO_PID and 0xFF).toByte()
        section[15] = 0xF0.toByte()
        section[16] = 0x00
        section[17] = 0x0F
        section[18] = (0xE0 or ((AUDIO_PID shr 8) and 0x1F)).toByte()
        section[19] = (AUDIO_PID and 0xFF).toByte()
        section[20] = 0xF0.toByte()
        section[21] = 0x00
        val crc = mpegCrc(section, 22)
        writeInt(section, 22, crc)
        val cc = pmtCc
        pmtCc = (pmtCc + 1) and 0x0F
        return packet(PMT_PID, cc, payloadStart = true, adaptationPcr = null, section)
    }

    private fun pes(
        streamId: Int,
        pid: Int,
        payload: ByteArray,
        ptsUs: Long,
        video: Boolean,
        key: Boolean,
    ): ByteArray {
        val pts = (ptsUs.coerceAtLeast(0L) * 90L) / 1_000L
        val header = ByteArray(14)
        header[0] = 0x00
        header[1] = 0x00
        header[2] = 0x01
        header[3] = streamId.toByte()
        val pesLen = if (video) 0 else (payload.size + 8).coerceAtMost(0xFFFF)
        header[4] = (pesLen shr 8).toByte()
        header[5] = pesLen.toByte()
        header[6] = 0x80.toByte()
        header[7] = 0x80.toByte()
        header[8] = 0x05
        writePts(header, 9, pts)
        val body = header + payload
        val out = java.io.ByteArrayOutputStream()
        var offset = 0
        var first = true
        while (offset < body.size) {
            val cc = if (video) {
                val n = videoCc
                videoCc = (videoCc + 1) and 0x0F
                n
            } else {
                val n = audioCc
                audioCc = (audioCc + 1) and 0x0F
                n
            }
            val pcr = if (first && video) pts * 300L else null
            val adapt = if (pcr != null) 8 else 0
            val room = 184 - adapt
            val take = minOf(room, body.size - offset)
            val slice = body.copyOfRange(offset, offset + take)
            out.write(packet(pid, cc, first, pcr, slice))
            offset += take
            first = false
        }
        return out.toByteArray()
    }

    private fun packet(
        pid: Int,
        cc: Int,
        payloadStart: Boolean,
        adaptationPcr: Long?,
        payload: ByteArray,
    ): ByteArray {
        val packet = ByteArray(188)
        packet[0] = 0x47
        packet[1] = ((if (payloadStart) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
        packet[2] = pid.toByte()
        val pointer = if (payloadStart && (pid == 0 || pid == PMT_PID)) 1 else 0
        val pcrBytes = if (adaptationPcr != null) 6 else 0
        val used = pointer + payload.size
        val roomWithoutAdapt = 184
        val needAdapt = adaptationPcr != null || used < roomWithoutAdapt
        var index = 4
        if (needAdapt) {
            packet[3] = (0x30 or (cc and 0x0F)).toByte()
            val adaptBody = 1 + pcrBytes
            val stuffing = (184 - 1 - adaptBody - used).coerceAtLeast(0)
            packet[4] = (adaptBody + stuffing).toByte()
            packet[5] = if (adaptationPcr != null) 0x10 else 0x00
            index = 6
            if (adaptationPcr != null) {
                writePcr(packet, 6, adaptationPcr)
                index = 12
            }
            repeat(stuffing) {
                packet[index++] = 0xFF.toByte()
            }
        } else {
            packet[3] = (0x10 or (cc and 0x0F)).toByte()
        }
        if (pointer == 1) {
            packet[index++] = 0x00
        }
        val copy = minOf(payload.size, 188 - index)
        System.arraycopy(payload, 0, packet, index, copy)
        return packet
    }

    companion object {
        const val PMT_PID = 0x20
        const val VIDEO_PID = 0x100
        const val AUDIO_PID = 0x101
    }
}

internal fun annexB(data: ByteArray): ByteArray {
    if (data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
        (data[2] == 1.toByte() || (data[2] == 0.toByte() && data[3] == 1.toByte()))
    ) {
        return data
    }
    val out = java.io.ByteArrayOutputStream()
    var i = 0
    while (i + 4 <= data.size) {
        val len = ((data[i].toInt() and 0xFF) shl 24) or
            ((data[i + 1].toInt() and 0xFF) shl 16) or
            ((data[i + 2].toInt() and 0xFF) shl 8) or
            (data[i + 3].toInt() and 0xFF)
        i += 4
        if (len <= 0 || i + len > data.size) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(data)
            return out.toByteArray()
        }
        out.write(byteArrayOf(0, 0, 0, 1))
        out.write(data, i, len)
        i += len
    }
    if (out.size() == 0) {
        out.write(byteArrayOf(0, 0, 0, 1))
        out.write(data)
    }
    return out.toByteArray()
}

internal fun startsWithSps(annex: ByteArray): Boolean {
    var i = 0
    while (i + 4 < annex.size) {
        if (annex[i] == 0.toByte() && annex[i + 1] == 0.toByte() &&
            (annex[i + 2] == 1.toByte() || (annex[i + 2] == 0.toByte() && annex[i + 3] == 1.toByte()))
        ) {
            val nal = if (annex[i + 2] == 1.toByte()) i + 3 else i + 4
            if (nal < annex.size && (annex[nal].toInt() and 0x1F) == 7) return true
            i = nal
        } else {
            i++
        }
    }
    return false
}

internal fun adtsFrame(aac: ByteArray, sampleRate: Int, channels: Int): ByteArray {
    val freq = when (sampleRate) {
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
    val chan = channels.coerceIn(1, 2)
    val len = aac.size + 7
    val out = ByteArray(len)
    out[0] = 0xFF.toByte()
    out[1] = 0xF1.toByte()
    out[2] = (((1) shl 6) or (freq shl 2) or (chan shr 2)).toByte()
    out[3] = (((chan and 3) shl 6) or (len shr 11)).toByte()
    out[4] = ((len shr 3) and 0xFF).toByte()
    out[5] = (((len and 7) shl 5) or 0x1F).toByte()
    out[6] = 0xFC.toByte()
    System.arraycopy(aac, 0, out, 7, aac.size)
    return out
}

private fun writePts(out: ByteArray, offset: Int, pts: Long) {
    out[offset] = (0x21 or (((pts shr 29) and 0x0E).toInt())).toByte()
    out[offset + 1] = ((pts shr 22) and 0xFF).toByte()
    out[offset + 2] = ((((pts shr 14) and 0xFE) or 1).toInt()).toByte()
    out[offset + 3] = ((pts shr 7) and 0xFF).toByte()
    out[offset + 4] = ((((pts shl 1) and 0xFE) or 1).toInt()).toByte()
}

private fun writePcr(out: ByteArray, offset: Int, pcr: Long) {
    val base = pcr / 300L
    val ext = (pcr % 300L).toInt()
    out[offset] = ((base shr 25) and 0xFF).toByte()
    out[offset + 1] = ((base shr 17) and 0xFF).toByte()
    out[offset + 2] = ((base shr 9) and 0xFF).toByte()
    out[offset + 3] = ((base shr 1) and 0xFF).toByte()
    out[offset + 4] = ((((base and 1) shl 7) or 0x7E or ((ext shr 8) and 1).toLong()).toInt()).toByte()
    out[offset + 5] = (ext and 0xFF).toByte()
}

private fun writeInt(out: ByteArray, offset: Int, value: Int) {
    out[offset] = (value ushr 24).toByte()
    out[offset + 1] = (value ushr 16).toByte()
    out[offset + 2] = (value ushr 8).toByte()
    out[offset + 3] = value.toByte()
}

private fun mpegCrc(data: ByteArray, length: Int): Int {
    var crc = 0xFFFFFFFF.toInt()
    for (i in 0 until length) {
        crc = crc xor ((data[i].toInt() and 0xFF) shl 24)
        repeat(8) {
            crc = if (crc and 0x80000000.toInt() != 0) {
                (crc shl 1) xor 0x04C11DB7
            } else {
                crc shl 1
            }
        }
    }
    return crc
}
