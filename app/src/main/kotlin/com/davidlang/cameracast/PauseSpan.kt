package com.davidlang.cameracast

/**
 * Pause length is the monotonic gap. The blank sample occupies that whole gap:
 * its timestamp is the last live sample, and the next live sample starts when the gap ends.
 */
object PauseSpan {
    fun length(monotonicStart: Long, monotonicEnd: Long): Long {
        check(monotonicEnd >= monotonicStart)
        return monotonicEnd - monotonicStart
    }

    fun blankTimestamps(lastLivePts: Long, gap: Long): BlankTimestamps {
        check(gap >= 0L)
        return BlankTimestamps(lastLivePts, lastLivePts + gap)
    }
}

data class BlankTimestamps(val blankPts: Long, val nextLivePts: Long) {
    val span: Long get() = nextLivePts - blankPts
}
