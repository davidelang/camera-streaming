package com.davidlang.cameracast

import kotlin.math.abs
import kotlin.math.hypot

enum class TouchAction { Down, Move, Up, Cancel }

data class TouchPoint(
    val id: Int,
    val action: TouchAction,
    val x: Float,
    val y: Float,
    val timeMs: Long,
)

sealed class GestureEvent {
    data class Focus(val x: Float, val y: Float) : GestureEvent()
    data object ToggleOverlay : GestureEvent()
    data class Pinch(val scale: Float) : GestureEvent()
    data class SwitchLens(val towardLonger: Boolean) : GestureEvent()
}

enum class LensEdge { None, Wider, Longer }

enum class VolumeKey { Up, Down }

enum class VolumeAction { ZoomIn, ZoomOut, ToggleOverlay, StartOrPauseResume, Stop }

/**
 * Current gesture choice: one tap focuses after the double-tap window, two taps toggle the
 * overlay, two fingers pinch only when the span changes, three-finger double tap switches lens.
 */
class GestureClassifier(
    private val doubleTapMs: Long = 300,
    private val tapSlop: Float = 40f,
    private val pinchSlop: Float = 12f,
) {
    private class Finger(val downX: Float, val downY: Float, var x: Float, var y: Float)

    private val down = LinkedHashMap<Int, Finger>()
    private var pendingX = 0f
    private var pendingY = 0f
    private var pendingAt = 0L
    private var pending = false
    private var lastTapAt = Long.MIN_VALUE / 4
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var tapCancelled = false
    private var pinchActive = false
    private var pinchBase = 0f
    private var lastSpan = 0f
    private var towardLonger = true
    private var sawThree = false
    private var threeMoved = false
    private var threeClosed = false
    private var lastThreeAt = Long.MIN_VALUE / 4

    fun onTouch(event: TouchPoint): List<GestureEvent> {
        val out = ArrayList<GestureEvent>()
        when (event.action) {
            TouchAction.Down -> {
                down[event.id] = Finger(event.x, event.y, event.x, event.y)
                if (down.size == 2) {
                    pending = false
                    tapCancelled = true
                    if (!sawThree) {
                        pinchBase = span()
                        lastSpan = pinchBase
                        pinchActive = true
                    }
                }
                if (down.size >= 3) {
                    sawThree = true
                    pinchActive = false
                    pending = false
                    tapCancelled = true
                    threeClosed = false
                }
            }
            TouchAction.Move -> {
                val finger = down[event.id] ?: return out
                finger.x = event.x
                finger.y = event.y
                if (sawThree && moved(finger)) threeMoved = true
                if (down.size == 2 && pinchActive && !sawThree) {
                    val now = span()
                    if (abs(now - pinchBase) > pinchSlop && abs(now - lastSpan) > 0.5f) {
                        towardLonger = now > pinchBase
                        val scale = if (pinchBase <= 1f) 1f else now / pinchBase
                        lastSpan = now
                        out.add(GestureEvent.Pinch(scale))
                    }
                }
            }
            TouchAction.Up, TouchAction.Cancel -> {
                val finger = down.remove(event.id)
                val wasThree = sawThree
                if (wasThree && !threeClosed) {
                    threeClosed = true
                    pinchActive = false
                    pending = false
                    tapCancelled = true
                    if (!threeMoved && event.action == TouchAction.Up) {
                        if (event.timeMs - lastThreeAt <= doubleTapMs) {
                            out.add(GestureEvent.SwitchLens(towardLonger))
                            lastThreeAt = Long.MIN_VALUE / 4
                        } else {
                            lastThreeAt = event.timeMs
                        }
                    } else {
                        lastThreeAt = Long.MIN_VALUE / 4
                    }
                } else if (down.size == 1 && !wasThree) {
                    pinchActive = false
                    pending = false
                    tapCancelled = true
                }
                if (down.isEmpty() && finger != null && !wasThree && !tapCancelled &&
                    event.action == TouchAction.Up && !moved(finger)
                ) {
                    val nearLast = event.timeMs - lastTapAt <= doubleTapMs &&
                        hypot(event.x - lastTapX, event.y - lastTapY) <= tapSlop
                    if (nearLast) {
                        pending = false
                        lastTapAt = Long.MIN_VALUE / 4
                        out.add(GestureEvent.ToggleOverlay)
                    } else {
                        pending = true
                        pendingX = event.x
                        pendingY = event.y
                        pendingAt = event.timeMs
                        lastTapAt = event.timeMs
                        lastTapX = event.x
                        lastTapY = event.y
                    }
                }
                if (down.isEmpty()) {
                    sawThree = false
                    threeMoved = false
                    threeClosed = false
                    tapCancelled = false
                    pinchActive = false
                }
            }
        }
        return out
    }

    fun onClock(timeMs: Long): List<GestureEvent> {
        if (!pending || timeMs - pendingAt < doubleTapMs) return emptyList()
        pending = false
        return listOf(GestureEvent.Focus(pendingX, pendingY))
    }

    private fun moved(finger: Finger): Boolean =
        hypot(finger.x - finger.downX, finger.y - finger.downY) > tapSlop

    private fun span(): Float {
        val pts = down.values.toList()
        if (pts.size < 2) return 0f
        return hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y)
    }
}

fun lensEdge(
    zoomRatio: Float,
    minZoom: Float,
    maxZoom: Float,
    currentIntrinsic: Float,
    widerIntrinsic: Float?,
    longerIntrinsic: Float?,
    pinchIn: Boolean?,
): LensEdge {
    val atMax = zoomRatio >= maxZoom - 0.02f
    val atMin = zoomRatio <= minZoom + 0.02f
    if ((pinchIn == true || atMax) && longerIntrinsic != null &&
        (atMax || currentIntrinsic * zoomRatio >= longerIntrinsic - 0.05f)
    ) {
        return LensEdge.Longer
    }
    if ((pinchIn == false || atMin) && widerIntrinsic != null &&
        (atMin || currentIntrinsic * zoomRatio <= widerIntrinsic + 0.05f)
    ) {
        return LensEdge.Wider
    }
    return LensEdge.None
}

class VolumeKeyClassifier(
    private val doubleWindowMs: Long = 300,
    private val longPressMs: Long = 500,
) {
    private val downAt = HashMap<VolumeKey, Long>()
    private val longFired = HashSet<VolumeKey>()
    private var pending: VolumeKey? = null
    private var pendingAt = 0L

    fun onDown(key: VolumeKey, timeMs: Long): VolumeAction? {
        if (downAt.containsKey(key)) return null
        downAt[key] = timeMs
        longFired.remove(key)
        return null
    }

    fun onUp(key: VolumeKey, timeMs: Long): VolumeAction? {
        val start = downAt.remove(key) ?: return null
        if (longFired.remove(key)) return null
        if (timeMs - start >= longPressMs) {
            pending = null
            return longAction(key)
        }
        if (pending == key && timeMs - pendingAt <= doubleWindowMs) {
            pending = null
            return if (key == VolumeKey.Up) VolumeAction.StartOrPauseResume else null
        }
        pending = key
        pendingAt = timeMs
        return null
    }

    fun onClock(timeMs: Long): VolumeAction? {
        for ((key, start) in downAt) {
            if (timeMs - start >= longPressMs && longFired.add(key)) {
                pending = null
                return longAction(key)
            }
        }
        val key = pending ?: return null
        if (timeMs - pendingAt >= doubleWindowMs) {
            pending = null
            return if (key == VolumeKey.Up) VolumeAction.ZoomIn else VolumeAction.ZoomOut
        }
        return null
    }

    private fun longAction(key: VolumeKey): VolumeAction =
        if (key == VolumeKey.Up) VolumeAction.Stop else VolumeAction.ToggleOverlay
}
