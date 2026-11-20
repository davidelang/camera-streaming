package com.davidlang.cameracast

/**
 * CameraX is tried on every take open unless this install already saw this camera
 * and this size miss. A hit is not stored. Another camera or another size stays on CameraX.
 */
enum class CaptureDriver { CameraX, Camera2 }

fun captureDriver(rememberedMiss: Boolean): CaptureDriver =
    if (rememberedMiss) CaptureDriver.Camera2 else CaptureDriver.CameraX

fun sizesMatch(arrivedWidth: Int, arrivedHeight: Int, expectedWidth: Int, expectedHeight: Int): Boolean =
    arrivedWidth == expectedWidth && arrivedHeight == expectedHeight && expectedWidth > 0 && expectedHeight > 0

fun missKey(cameraId: String, width: Int, height: Int): String = "$cameraId:${width}x$height"

fun memoryCurrent(storedVersion: String, storedBuild: String, version: String, build: String): Boolean =
    storedVersion.isNotEmpty() && storedVersion == version && storedBuild == build

fun keptMisses(
    storedVersion: String,
    storedBuild: String,
    version: String,
    build: String,
    misses: Set<String>,
): Set<String> = if (memoryCurrent(storedVersion, storedBuild, version, build)) misses else emptySet()

/** A matching size adds nothing. A miss is only this camera and this size. */
fun missesAfterOpen(
    previous: Set<String>,
    cameraId: String,
    expected: FrameSize,
    arrivedWidth: Int,
    arrivedHeight: Int,
): Set<String> {
    if (sizesMatch(arrivedWidth, arrivedHeight, expected.width, expected.height)) return previous
    return previous + missKey(cameraId, expected.width, expected.height)
}

fun sameRecordingSize(previous: FrameSize?, next: FrameSize): Boolean =
    previous != null && previous.width == next.width && previous.height == next.height

enum class TakeEnd { Pause, Switch, Finish }
