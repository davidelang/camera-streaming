package com.davidlang.cameracast

/**
 * Tip sentences both store builds may show (DESIGN F32, F33). They live in main so the
 * translation catalog sees them. Play Billing code is in src/play; PayPal and Zelle are only in
 * src/sideload, so the Play build carries neither.
 */
internal object TipText {
    fun heading() = S("Support development")
    fun body() = S("Tips are optional. Every feature works without them.")
    fun tip() = S("Tip")
    fun unavailable() = S("Tips are not available right now.")
    fun thanks() = S("Thank you for the tip!")
    fun pending() = S("Your tip is pending. It finishes once the payment clears.")
}
