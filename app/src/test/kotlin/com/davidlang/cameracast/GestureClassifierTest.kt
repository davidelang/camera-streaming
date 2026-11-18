package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureClassifierTest {
    @Test
    fun singleTapIsFocusAfterTheWindowAndIsNotADoubleTap() {
        val gestures = GestureClassifier()
        assertTrue(gestures.onTouch(point(0, TouchAction.Down, 10f, 12f, 0)).isEmpty())
        assertTrue(gestures.onTouch(point(0, TouchAction.Up, 10f, 12f, 40)).isEmpty())
        assertTrue(gestures.onClock(339).isEmpty())
        val focus = gestures.onClock(340)
        assertEquals(listOf(GestureEvent.Focus(10f, 12f)), focus)

        val doubled = GestureClassifier()
        doubled.onTouch(point(0, TouchAction.Down, 10f, 12f, 0))
        doubled.onTouch(point(0, TouchAction.Up, 10f, 12f, 40))
        val second = doubled.onTouch(point(0, TouchAction.Down, 12f, 14f, 200)) +
            doubled.onTouch(point(0, TouchAction.Up, 12f, 14f, 230))
        assertEquals(listOf(GestureEvent.ToggleOverlay), second)
        assertTrue(doubled.onClock(600).isEmpty())
    }

    @Test
    fun secondPointerCancelsATapAndPinchesOnlyWhenTheSpanChanges() {
        val gestures = GestureClassifier()
        gestures.onTouch(point(0, TouchAction.Down, 100f, 100f, 0))
        assertTrue(gestures.onTouch(point(0, TouchAction.Up, 100f, 100f, 20)).isEmpty())
        gestures.onTouch(point(0, TouchAction.Down, 100f, 100f, 40))
        val second = gestures.onTouch(point(1, TouchAction.Down, 140f, 100f, 50))
        assertTrue(second.none { it is GestureEvent.Pinch || it is GestureEvent.Focus })
        val held = gestures.onTouch(point(1, TouchAction.Move, 140f, 100f, 60))
        assertTrue(held.none { it is GestureEvent.Pinch || it is GestureEvent.Focus })
        val spread = gestures.onTouch(point(1, TouchAction.Move, 220f, 100f, 80))
        assertTrue(spread.any { it is GestureEvent.Pinch })
        assertTrue(spread.none { it is GestureEvent.Focus || it is GestureEvent.ToggleOverlay })
        assertTrue(gestures.onClock(400).none { it is GestureEvent.Focus || it is GestureEvent.ToggleOverlay })
    }

    @Test
    fun threeFingerDoubleTapIsNotAPinch() {
        val gestures = GestureClassifier()
        val first = threeFingers(gestures, 0L)
        assertTrue(first.none { it is GestureEvent.Pinch || it is GestureEvent.SwitchLens })
        val moved = GestureClassifier()
        moved.onTouch(point(0, TouchAction.Down, 10f, 20f, 0))
        moved.onTouch(point(1, TouchAction.Down, 40f, 20f, 5))
        moved.onTouch(point(2, TouchAction.Down, 70f, 20f, 10))
        val dragged = moved.onTouch(point(1, TouchAction.Move, 240f, 20f, 20))
        assertTrue(dragged.none { it is GestureEvent.Pinch })
        val second = threeFingers(gestures, 200L)
        assertTrue(second.any { it is GestureEvent.SwitchLens })
        assertTrue(second.none { it is GestureEvent.Pinch })
    }

    private fun threeFingers(gestures: GestureClassifier, time: Long): List<GestureEvent> {
        val out = ArrayList<GestureEvent>()
        out += gestures.onTouch(point(0, TouchAction.Down, 10f, 20f, time))
        out += gestures.onTouch(point(1, TouchAction.Down, 50f, 20f, time + 1))
        out += gestures.onTouch(point(2, TouchAction.Down, 90f, 20f, time + 2))
        out += gestures.onTouch(point(0, TouchAction.Up, 12f, 22f, time + 30))
        out += gestures.onTouch(point(1, TouchAction.Up, 52f, 22f, time + 40))
        out += gestures.onTouch(point(2, TouchAction.Up, 92f, 22f, time + 50))
        return out
    }

    private fun point(id: Int, action: TouchAction, x: Float, y: Float, timeMs: Long): TouchPoint =
        TouchPoint(id, action, x, y, timeMs)
}
