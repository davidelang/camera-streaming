package com.davidlang.cameracast

/**
 * Pause length is the monotonic gap. The black sample starts one tick after the last
 * live timestamp and is held for that whole gap. It does not share the live sample's timestamp.
 */
object PauseSpan {
    fun length(monotonicStart: Long, monotonicEnd: Long): Long {
        check(monotonicEnd >= monotonicStart)
        return monotonicEnd - monotonicStart
    }

    fun blankTimestamps(lastLivePts: Long, gap: Long): BlankTimestamps {
        check(gap >= 0L)
        val blankPts = lastLivePts + 1L
        return BlankTimestamps(blankPts, blankPts + gap)
    }
}

data class BlankTimestamps(val blankPts: Long, val nextLivePts: Long) {
    val span: Long get() = nextLivePts - blankPts
}
