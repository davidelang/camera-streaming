package com.davidlang.cameracast

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/**
 * Builds outside Google Play (F-Droid, GitHub, sideload; DESIGN F33): tips by PayPal and Zelle.
 * No billing library; PayPal opens in the browser. INTERNET is for local Chromecast setup. A blank value hides its
 * line, and with both blank the whole section stays hidden.
 */
internal class TipSection(private val activity: AppCompatActivity) {
    init {
        val items = activity.findViewById<LinearLayout>(R.id.tip_items)
        if (PAYPAL_URL.isNotBlank()) {
            val button = activity.layoutInflater.inflate(R.layout.tip_choice, items, false) as MaterialButton
            button.text = S("PayPal")
            button.setOnClickListener { openPayPal() }
            items.addView(button)
        }
        if (ZELLE.isNotBlank()) {
            activity.findViewById<TextView>(R.id.tip_status).apply {
                text = S("Zelle: %1\$s", ZELLE)
                visibility = View.VISIBLE
            }
        }
        if (PAYPAL_URL.isNotBlank() || ZELLE.isNotBlank()) {
            activity.findViewById<View>(R.id.tip_section).visibility = View.VISIBLE
        }
    }

    fun destroy() = Unit

    private fun openPayPal() {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAYPAL_URL)))
        } catch (_: ActivityNotFoundException) {
        }
    }

    companion object {
        private const val PAYPAL_URL = "https://paypal.me/todlang"
        private const val ZELLE = "david@lang.hm"

        /** Nothing to finish: these builds have no billing. */
        fun finishStartedTip(context: Context) = Unit
    }
}
