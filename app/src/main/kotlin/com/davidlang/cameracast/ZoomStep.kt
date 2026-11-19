package com.davidlang.cameracast

/** Linear zoom runs from 0 to 1. A step past either end stays there. */
object ZoomStep {
    const val SLOW = 0.02f
    const val FAST = 0.06f

    fun next(current: Float, delta: Float): Float = (current + delta).coerceIn(0f, 1f)
}
