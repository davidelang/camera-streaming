package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseSpanTest {
    @Test
    fun lengthEqualsTheMonotonicGap() {
        val start = 1_000_000_000L
        val end = start + 2_500_000_000L
        val gap = PauseSpan.length(start, end)
        assertEquals(2_500_000_000L, gap)
        val lastLive = 40_000L
        val stamps = PauseSpan.blankTimestamps(lastLive, gap)
        assertTrue(stamps.blankPts > lastLive)
        assertEquals(gap, stamps.span)
        assertEquals(stamps.blankPts + gap, stamps.nextLivePts)
    }
}
