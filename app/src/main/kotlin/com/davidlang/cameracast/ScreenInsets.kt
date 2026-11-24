package com.davidlang.cameracast

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Pads one view for the status and navigation bars. Does not change the camera picture. */
fun padForSystemBars(view: View) {
    val left = view.paddingLeft
    val top = view.paddingTop
    val right = view.paddingRight
    val bottom = view.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(view) { target, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        target.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
        insets
    }
    ViewCompat.requestApplyInsets(view)
}

/** Pads a top app bar for top/horizontal bars and cutouts, and content for bottom/horizontal bars, cutouts, and IME. */
fun padForSystemBars(topBar: View, content: View) {
    val topLeft = topBar.paddingLeft
    val topTop = topBar.paddingTop
    val topRight = topBar.paddingRight
    val topBottom = topBar.paddingBottom
    val contentLeft = content.paddingLeft
    val contentTop = content.paddingTop
    val contentRight = content.paddingRight
    val contentBottom = content.paddingBottom
    val host = (topBar.parent as? View) ?: topBar
    ViewCompat.setOnApplyWindowInsetsListener(host) { _, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val bottomBars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime(),
        )
        topBar.setPadding(topLeft + bars.left, topTop + bars.top, topRight + bars.right, topBottom)
        content.setPadding(
            contentLeft + bars.left,
            contentTop,
            contentRight + bars.right,
            contentBottom + bottomBars.bottom,
        )
        insets
    }
    ViewCompat.requestApplyInsets(host)
}
