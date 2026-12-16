package com.davidlang.cameracast

import kotlin.math.abs

const val CAMERA_PICK_PICK = "pick"
const val CAMERA_PICK_CYCLE = "cycle"

fun advancedCamerasDefault(): Boolean = false

fun rearLensesAsOneDefault(): Boolean = true

enum class RearKind { Wide, Main, Long, Only }

data class BuiltInLens(
    val id: String,
    val front: Boolean,
    val intrinsic: Float,
    val focalMm: Float? = null,
    val physicalIds: List<String> = emptyList(),
)

data class PickerEntry(
    val id: String,
    val front: Boolean,
    val intrinsic: Float,
    val focalMm: Float?,
    val rearKind: RearKind?,
    val grouped: Boolean,
    val externalName: String? = null,
)

data class CameraTap(val openList: Boolean, val nextId: String?)

fun canonicalCameraPick(stored: String?): String =
    if (stored == CAMERA_PICK_CYCLE) CAMERA_PICK_CYCLE else CAMERA_PICK_PICK

/** Advanced off, or rear lenses grouped, still crosses. Each lens does not. */
fun crossesRearLenses(advanced: Boolean, rearAsOne: Boolean): Boolean =
    !advanced || rearAsOne

fun eachLensSelected(advanced: Boolean, rearAsOne: Boolean): Boolean =
    advanced && !rearAsOne

fun zoomOwner(eachLens: Boolean, cameraId: String, front: Boolean): String =
    if (eachLens) "id:$cameraId" else if (front) "facing:front" else "facing:back"

fun rearKindOf(intrinsic: Float, backIntrinsics: List<Float>): RearKind {
    if (backIntrinsics.size <= 1) return RearKind.Only
    val min = backIntrinsics.min()
    val max = backIntrinsics.max()
    return when {
        intrinsic <= min + 0.05f && intrinsic < 0.95f -> RearKind.Wide
        intrinsic >= max - 0.05f && intrinsic > 1.05f -> RearKind.Long
        else -> RearKind.Main
    }
}

/**
 * Reported cameras that can be opened, plus a physical camera that can be
 * opened on its own and is not already in that list.
 */
fun eachLensList(
    reported: List<BuiltInLens>,
    openableIds: Set<String>,
    described: Map<String, BuiltInLens>,
): List<BuiltInLens> {
    val result = ArrayList<BuiltInLens>()
    val seen = HashSet<String>()
    for (camera in reported) {
        if (camera.id.isEmpty() || camera.id !in openableIds || camera.id in seen) continue
        result.add(camera)
        seen.add(camera.id)
    }
    for (camera in reported) {
        for (physical in camera.physicalIds) {
            if (physical in seen || physical !in openableIds) continue
            val lens = described[physical] ?: continue
            if (lens.id != physical || lens.id in seen) continue
            result.add(lens)
            seen.add(physical)
        }
    }
    return result
}

/**
 * Advanced off keeps the first front in CameraX order. On, every front is
 * listed from the widest intrinsic to the longest.
 */
fun orderedFronts(advanced: Boolean, cameraOrder: List<BuiltInLens>): List<BuiltInLens> {
    if (cameraOrder.isEmpty()) return emptyList()
    if (!advanced) return listOf(cameraOrder.first())
    return cameraOrder.sortedWith(
        compareBy<BuiltInLens> { it.intrinsic }.thenBy { it.focalMm ?: 0f }.thenBy { it.id },
    )
}

/** Focal length over the default camera's focal length. Null when either length is missing. */
fun intrinsicFromFocal(focalMm: Float, defaultFocalMm: Float): Float? {
    if (!focalMm.isFinite() || !defaultFocalMm.isFinite()) return null
    if (focalMm <= 0f || defaultFocalMm <= 0f) return null
    return focalMm / defaultFocalMm
}

fun pickerEntries(
    reported: List<BuiltInLens>,
    openableIds: Set<String>,
    described: Map<String, BuiltInLens>,
    rearAsOne: Boolean,
    rearIntrinsic: Float,
): List<PickerEntry> {
    if (rearAsOne) {
        // A described physical is not the grouped camera. Its zoom is not the
        // CameraX zoom that crosses lenses, and a placeholder intrinsic of 1
        // would otherwise take this slot and then leave the list.
        val grouped = reported.filter { it.id.isNotEmpty() && it.id in openableIds }
        val list = ArrayList<PickerEntry>()
        val rear = grouped.filter { !it.front }.minByOrNull { abs(it.intrinsic - rearIntrinsic) }
        if (rear != null) {
            list.add(PickerEntry(rear.id, false, rear.intrinsic, null, RearKind.Only, grouped = true))
        }
        val front = grouped.filter { it.front }.minByOrNull { abs(it.intrinsic - 1f) }
        if (front != null) {
            list.add(PickerEntry(front.id, true, front.intrinsic, null, null, grouped = true))
        }
        return list
    }
    val open = eachLensList(reported, openableIds, described)
    val backIntrinsics = open.filter { !it.front }.map { it.intrinsic }
    return cycleOrder(open.map { lens ->
        PickerEntry(
            lens.id,
            lens.front,
            lens.intrinsic,
            lens.focalMm,
            if (lens.front) null else rearKindOf(lens.intrinsic, backIntrinsics),
            grouped = false,
        )
    })
}

/** The overlay can open these. A described physical stays only when this set contains it. */
fun shownCameras(entries: List<PickerEntry>, bindableIds: Set<String>): List<PickerEntry> =
    entries.filter { it.id in bindableIds }

fun cycleOrder(entries: List<PickerEntry>): List<PickerEntry> {
    val rear = entries.filter { !it.front }.sortedWith(
        compareBy<PickerEntry> { it.intrinsic }.thenBy { it.focalMm ?: 0f }.thenBy { it.id },
    )
    val front = entries.filter { it.front }.sortedWith(
        compareBy<PickerEntry> { it.intrinsic }.thenBy { it.focalMm ?: 0f }.thenBy { it.id },
    )
    return rear + front
}

fun cycleNext(entries: List<PickerEntry>, currentId: String): PickerEntry? {
    val order = cycleOrder(entries)
    if (order.isEmpty()) return null
    val index = order.indexOfFirst { it.id == currentId }
    if (index < 0) return order.first()
    return order[(index + 1) % order.size]
}

fun onCameraTap(pick: String, entries: List<PickerEntry>, currentId: String): CameraTap {
    if (canonicalCameraPick(pick) == CAMERA_PICK_CYCLE) {
        return CameraTap(openList = false, nextId = cycleNext(entries, currentId)?.id)
    }
    return CameraTap(openList = true, nextId = null)
}

fun nextRearIntrinsic(current: Float, longer: Boolean, backs: List<Float>, cross: Boolean): Float? {
    if (!cross) return null
    val sorted = backs.sorted()
    val index = sorted.indexOfFirst { abs(it - current) < 0.05f }
    if (index < 0) return null
    val next = if (longer) index + 1 else index - 1
    if (next !in sorted.indices) return null
    return sorted[next]
}

fun cameraLabel(entry: PickerEntry): String {
    if (isUsbCameraId(entry.id)) {
        val name = entry.externalName?.trim().orEmpty()
        return if (name.isEmpty()) S("USB camera") else name
    }
    if (entry.grouped) return if (entry.front) S("Front") else S("Back")
    val facing = if (entry.front) S("Front") else S("Back")
    val focal = entry.focalMm
    if (focal != null && focal > 0f) return S("%1\$s %2$.1f mm", facing, focal)
    if (entry.front) return facing
    return when (entry.rearKind) {
        RearKind.Wide -> S("Back wide")
        RearKind.Long -> S("Back long")
        RearKind.Main -> S("Back main")
        RearKind.Only, null -> S("Back")
    }
}
