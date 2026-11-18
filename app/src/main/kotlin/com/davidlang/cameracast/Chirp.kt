package com.davidlang.cameracast

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * Sync-mark PCM: two identical logarithmic sweeps and the silence between them.
 * [sampleAt] places that mark on a timeline at an offset. No Android audio APIs.
 */
object Chirp {
    const val SAMPLE_RATE = 48_000
    const val SWEEP_MS = 80
    const val GAP_MS = 200
    const val START_HZ = 2_000.0
    const val END_HZ = 6_000.0

    private val pcm: ShortArray = buildMark()

    fun markPcm(): ShortArray = pcm.copyOf()

    fun markSamples(): Int = pcm.size

    fun sweepSamples(): Int = SAMPLE_RATE * SWEEP_MS / 1000

    fun gapSamples(): Int = SAMPLE_RATE * GAP_MS / 1000

    /** Sample index where the first sweep starts. Not a measured acoustic delay. */
    fun offsetSamples(offsetMs: Long): Long {
        if (offsetMs <= 0L) return 0L
        return offsetMs * SAMPLE_RATE / 1000L
    }

    fun sampleAt(timelineSample: Long, offsetMs: Long): Short {
        if (timelineSample < 0L) return 0
        val local = timelineSample - offsetSamples(offsetMs)
        if (local < 0L || local >= pcm.size) return 0
        return pcm[local.toInt()]
    }

    private fun buildMark(): ShortArray {
        val sweep = sweepPcm()
        val gap = gapSamples()
        val out = ShortArray(sweep.size + gap + sweep.size)
        sweep.copyInto(out, 0)
        sweep.copyInto(out, sweep.size + gap)
        return out
    }

    private fun sweepPcm(): ShortArray {
        val count = sweepSamples()
        val out = ShortArray(count)
        val duration = SWEEP_MS / 1000.0
        val ratio = END_HZ / START_HZ
        val logRatio = ln(ratio)
        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val cycles = START_HZ * duration * (ratio.pow(t / duration) - 1.0) / logRatio
            val value = sin(2.0 * PI * cycles)
            out[i] = (value * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }
}
