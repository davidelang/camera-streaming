package com.davidlang.cameracast

enum class UsbStallDecision {
    None,
    NoFrame,
    Undecoded,
    DecodedStopped,
}

enum class UsbRecovery {
    Stay,
    Reopen,
    Leave,
}

/** Why the USB camera was left. The sentences live at the call site. */
enum class UsbLeaveKind {
    Removed,
    PictureStopped,
}

/**
 * Stall and start checks over decoded frames.
 * [warmupMs] delays the start window until a thermal hold-back has ended.
 * A decoded time counts even when the picture was held back.
 */
fun usbStallDecision(
    nowMs: Long,
    streamStartedMs: Long,
    warmupMs: Long,
    rawFrameMs: Long,
    decodedFrameMs: Long,
    startWindowMs: Long = 4_000L,
    stallMs: Long = 2_000L,
): UsbStallDecision {
    if (streamStartedMs == 0L) return UsbStallDecision.None
    if (decodedFrameMs != 0L) {
        return if (nowMs - decodedFrameMs > stallMs) {
            UsbStallDecision.DecodedStopped
        } else {
            UsbStallDecision.None
        }
    }
    val readyAt = streamStartedMs + warmupMs.coerceAtLeast(0L)
    if (nowMs - readyAt > startWindowMs) {
        return if (rawFrameMs == 0L) UsbStallDecision.NoFrame else UsbStallDecision.Undecoded
    }
    return UsbStallDecision.None
}

/** Two reopens while the device is still connected, then leave. A gone device leaves at once. */
fun usbRecoveryStep(decision: UsbStallDecision, stillConnected: Boolean, reopenTries: Int): UsbRecovery {
    if (decision == UsbStallDecision.None) return UsbRecovery.Stay
    if (!stillConnected || reopenTries >= 2) return UsbRecovery.Leave
    return UsbRecovery.Reopen
}

fun usbLeaveKind(stillConnected: Boolean): UsbLeaveKind =
    if (stillConnected) UsbLeaveKind.PictureStopped else UsbLeaveKind.Removed
