package com.davidlang.cameracast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvancedCameraTest {
    @Test
    fun cycleOrderWalksWiderToLongerThenFront() {
        val entries = eachLenses()
        val order = cycleOrder(entries)
        assertEquals(listOf("wide", "main", "long", "phys-open", "front"), order.map { it.id })
        var id = "wide"
        val seen = ArrayList<String>()
        repeat(order.size) {
            seen.add(id)
            id = cycleNext(order, id)!!.id
        }
        assertEquals(order.map { it.id }, seen)
        assertEquals("wide", cycleNext(order, "front")!!.id)
    }

    @Test
    fun pickIsTheDefaultAndCycleAdvances() {
        assertFalse(advancedCamerasDefault())
        assertTrue(rearLensesAsOneDefault())
        assertEquals(CAMERA_PICK_PICK, canonicalCameraPick(null))
        assertEquals(CAMERA_PICK_PICK, canonicalCameraPick("other"))
        val entries = eachLenses()
        val pick = onCameraTap(canonicalCameraPick(null), entries, "wide")
        assertTrue(pick.openList)
        assertNull(pick.nextId)
        val cycle = onCameraTap(CAMERA_PICK_CYCLE, entries, "wide")
        assertFalse(cycle.openList)
        assertEquals("main", cycle.nextId)
    }

    @Test
    fun rearLensesAsOneKeepsOneRearEntry() {
        val entries = pickerEntries(sample(), openable(), described(), rearAsOne = true, rearIntrinsic = 1f)
        assertEquals(listOf("main"), entries.filter { !it.front }.map { it.id })
        assertEquals(listOf("front"), entries.filter { it.front }.map { it.id })
        assertEquals(2, entries.size)
    }

    @Test
    fun eachLensKeepsZoomOffTheNeighbour() {
        val raw = pickerEntries(sample(), openable(), described(), rearAsOne = false, rearIntrinsic = 1f)
        assertTrue(raw.any { it.id == "phys-open" })
        assertFalse(raw.any { it.id == "phys-locked" })
        assertEquals(1, raw.count { it.id == "wide" })
        val shown = shownCameras(raw, setOf("wide", "main", "long", "front", "phys-open"))
        assertTrue(shown.any { it.id == "phys-open" })
        assertFalse(shownCameras(raw, setOf("wide", "main", "long", "front")).any { it.id == "phys-open" })
        val memory = HashMap<String, Float>()
        memory[zoomOwner(eachLens = true, cameraId = "wide", front = false)] = 4f
        assertEquals(4f, memory[zoomOwner(true, "wide", false)]!!, 0f)
        assertFalse(memory.containsKey(zoomOwner(true, "long", false)))
        assertNull(
            nextRearIntrinsic(
                0.5f,
                longer = true,
                backs = listOf(0.5f, 1f, 2f, 4f),
                cross = crossesRearLenses(advanced = true, rearAsOne = false),
            ),
        )
        val crossed = nextRearIntrinsic(
            0.5f,
            longer = true,
            backs = listOf(0.5f, 1f, 2f),
            cross = crossesRearLenses(advanced = true, rearAsOne = true),
        )
        assertEquals(1f, crossed!!, 0.001f)
        assertFalse(memory.containsKey(zoomOwner(true, "long", false)))
    }

    @Test
    fun describedIntrinsicOneDoesNotReplaceTheGroupedRear() {
        val reported = listOf(
            BuiltInLens("wide", front = false, intrinsic = 0.6f, physicalIds = listOf("phys")),
            BuiltInLens("long", front = false, intrinsic = 2f),
            BuiltInLens("front", front = true, intrinsic = 1f),
        )
        val described = mapOf(
            "phys" to BuiltInLens("phys", front = false, intrinsic = 1f, focalMm = 6f),
        )
        val openable = setOf("wide", "long", "front", "phys")
        val grouped = pickerEntries(reported, openable, described, rearAsOne = true, rearIntrinsic = 1f)
        assertEquals(listOf("wide", "front"), grouped.map { it.id })
        val each = pickerEntries(reported, openable, described, rearAsOne = false, rearIntrinsic = 1f)
        assertTrue(each.any { it.id == "phys" })
        assertTrue(shownCameras(each, openable).any { it.id == "phys" })
        assertEquals(2f, intrinsicFromFocal(12f, 6f)!!, 0.001f)
        assertNull(intrinsicFromFocal(0f, 6f))
    }

    @Test
    fun advancedOffKeepsTheFirstFront() {
        val fronts = listOf(
            BuiltInLens("main-front", front = true, intrinsic = 1f),
            BuiltInLens("wide-front", front = true, intrinsic = 0.6f),
        )
        assertEquals(listOf("main-front"), orderedFronts(false, fronts).map { it.id })
        assertEquals(listOf("wide-front", "main-front"), orderedFronts(true, fronts).map { it.id })
    }

    private fun eachLenses(): List<PickerEntry> =
        pickerEntries(sample(), openable(), described(), rearAsOne = false, rearIntrinsic = 1f)

    private fun sample(): List<BuiltInLens> = listOf(
        BuiltInLens("wide", front = false, intrinsic = 0.5f, focalMm = 2.2f),
        BuiltInLens(
            "main",
            front = false,
            intrinsic = 1f,
            focalMm = 6.8f,
            physicalIds = listOf("phys-locked", "phys-open", "wide"),
        ),
        BuiltInLens("long", front = false, intrinsic = 2f, focalMm = 18f),
        BuiltInLens("front", front = true, intrinsic = 1f, focalMm = 2.5f),
    )

    private fun openable(): Set<String> = setOf("wide", "main", "long", "front", "phys-open")

    private fun described(): Map<String, BuiltInLens> = mapOf(
        "phys-open" to BuiltInLens("phys-open", front = false, intrinsic = 4f, focalMm = 24f),
    )
}
