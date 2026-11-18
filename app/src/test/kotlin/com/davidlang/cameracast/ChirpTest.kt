package com.davidlang.cameracast

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChirpTest {
    @Test
    fun markIsTwoMatchingLogSweepsWithASilentGap() {
        assertEquals(48_000, Chirp.SAMPLE_RATE)
        assertEquals(80, Chirp.SWEEP_MS)
        assertEquals(200, Chirp.GAP_MS)
        assertEquals(2_000.0, Chirp.START_HZ, 0.0)
        assertEquals(6_000.0, Chirp.END_HZ, 0.0)
        val sweep = Chirp.SAMPLE_RATE * Chirp.SWEEP_MS / 1000
        val gap = Chirp.SAMPLE_RATE * Chirp.GAP_MS / 1000
        val pcm = Chirp.markPcm()
        assertEquals(sweep + gap + sweep, pcm.size)
        assertEquals(pcm.size, Chirp.markSamples())
        for (i in 0 until gap) {
            assertEquals(0, pcm[sweep + i].toInt())
        }
        for (i in 0 until sweep) {
            assertEquals(pcm[i].toInt(), pcm[sweep + gap + i].toInt())
        }
        val expected = expectedSweep(sweep)
        for (i in expected.indices) {
            assertEquals(expected[i].toInt(), pcm[i].toInt())
        }
        val early = crossings(pcm, 0, Chirp.SAMPLE_RATE / 100)
        val lateStart = sweep - Chirp.SAMPLE_RATE / 100
        val late = crossings(pcm, lateStart, sweep)
        assertTrue(early > 20)
        assertTrue(late > early * 2)
    }

    @Test
    fun sampleAtPlacesTheMarkAtTheOffset() {
        val offsetMs = 50L
        val start = Chirp.offsetSamples(offsetMs)
        assertEquals(0, Chirp.sampleAt(start - 1, offsetMs).toInt())
        val mark = Chirp.markPcm()
        for (i in mark.indices) {
            assertEquals(mark[i].toInt(), Chirp.sampleAt(start + i, offsetMs).toInt())
        }
        assertEquals(0, Chirp.sampleAt(start + mark.size, offsetMs).toInt())
        val sweep = Chirp.sweepSamples()
        val gap = Chirp.gapSamples()
        assertEquals(mark[0].toInt(), Chirp.sampleAt(start + sweep + gap, offsetMs).toInt())
    }

    private fun expectedSweep(count: Int): ShortArray {
        val duration = Chirp.SWEEP_MS / 1000.0
        val ratio = Chirp.END_HZ / Chirp.START_HZ
        val logRatio = ln(ratio)
        val out = ShortArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / Chirp.SAMPLE_RATE
            val cycles = Chirp.START_HZ * duration * (ratio.pow(t / duration) - 1.0) / logRatio
            val value = sin(2.0 * PI * cycles)
            out[i] = (value * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun crossings(pcm: ShortArray, from: Int, until: Int): Int {
        var count = 0
        var prev = pcm[from].toInt()
        for (i in from + 1 until until) {
            val cur = pcm[i].toInt()
            if ((prev < 0 && cur >= 0) || (prev >= 0 && cur < 0)) count++
            prev = cur
        }
        return count
    }
}
