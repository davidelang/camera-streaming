package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Test

class PauseSpanTest {
    @Test
    fun lengthEqualsTheMonotonicGap() {
        val start = 1_000_000_000L
        val end = start + 2_500_000_000L
        val gap = PauseSpan.length(start, end)
        assertEquals(2_500_000_000L, gap)
        val stamps = PauseSpan.blankTimestamps(40_000L, gap)
        assertEquals(gap, stamps.span)
        assertEquals(40_000L, stamps.blankPts)
        assertEquals(40_000L + gap, stamps.nextLivePts)
    }
}
