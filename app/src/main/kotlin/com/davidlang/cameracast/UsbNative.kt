package com.davidlang.cameracast

internal object UsbNative {
    private var loaded = false
    private var failed = false

    fun available(): Boolean {
        if (loaded) return true
        if (failed) return false
        return try {
            System.loadLibrary("cameracastusb")
            loaded = true
            true
        } catch (_: UnsatisfiedLinkError) {
            failed = true
            false
        }
    }

    @JvmStatic external fun open(fd: Int): Boolean
    @JvmStatic external fun modes(): IntArray
    @JvmStatic external fun start(pixel: Int, width: Int, height: Int, fps: Int): Boolean
    @JvmStatic external fun stop()
    @JvmStatic external fun close()
    @JvmStatic external fun takeFrame(dst: ByteArray): Int
    @JvmStatic external fun frameKind(): Int
    @JvmStatic external fun audioOpen(): Boolean
    @JvmStatic external fun audioChannels(): Int
    @JvmStatic external fun audioRate(): Int
    @JvmStatic external fun audioPacketBytes(): Int
    @JvmStatic external fun audioIntervalUs(): Int
    @JvmStatic external fun takeAudio(dst: ByteArray): Int
    @JvmStatic external fun zoomMin(): Int
    @JvmStatic external fun zoomMax(): Int
    @JvmStatic external fun setZoom(value: Int)
}
