package com.davidlang.cameracast

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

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
    private const val PROBE_SAMPLES = 192

    private val pcm: ShortArray = buildMark()
    private val sweepNorm: Double = sweepNormOf(pcm, SAMPLE_RATE * SWEEP_MS / 1000)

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

    /**
     * Sample index where the first sweep matches [heard], or null.
     * The search covers one second before and one second after [expected].
     */
    fun findChirpStart(heard: ShortArray, expected: Int): Int? {
        val sweep = sweepSamples()
        if (sweep <= 0 || heard.size < sweep) return null
        val from = (expected - SAMPLE_RATE).coerceAtLeast(0)
        val to = (expected + SAMPLE_RATE).coerceAtMost(heard.size - sweep)
        if (to < from) return null
        val probe = PROBE_SAMPLES.coerceAtMost(sweep)
        var bestAt = -1
        var best = 0.0
        var at = from
        while (at <= to) {
            val score = sweepScore(heard, at, probe)
            if (score > best + 0.002) {
                best = score
                bestAt = at
            }
            at += 1
        }
        if (bestAt < 0) return null
        var confirmAt = bestAt
        var confirm = 0.0
        val refineFrom = (bestAt - probe).coerceAtLeast(from)
        val refineTo = (bestAt + probe).coerceAtMost(to)
        for (i in refineFrom..refineTo) {
            val score = sweepScore(heard, i, sweep)
            if (score > confirm) {
                confirm = score
                confirmAt = i
            }
        }
        return if (confirm >= 0.55) confirmAt else null
    }

    private fun sweepScore(heard: ShortArray, at: Int, sweep: Int): Double {
        var dot = 0.0
        var energy = 0.0
        for (i in 0 until sweep) {
            val sample = heard[at + i].toDouble()
            dot += sample * pcm[i]
            energy += sample * sample
        }
        if (energy < 1.0 || sweepNorm <= 0.0) return 0.0
        return dot / (sqrt(energy) * sweepNorm)
    }

    private fun sweepNormOf(samples: ShortArray, sweep: Int): Double {
        var energy = 0.0
        val count = sweep.coerceAtMost(samples.size)
        for (i in 0 until count) {
            val sample = samples[i].toDouble()
            energy += sample * sample
        }
        return sqrt(energy)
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
