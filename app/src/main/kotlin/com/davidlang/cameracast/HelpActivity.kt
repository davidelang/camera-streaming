package com.davidlang.cameracast

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

class HelpActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_help)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        padForSystemBars(findViewById(R.id.screen))
        findViewById<Button>(R.id.close).apply {
            text = S("Close")
            setOnClickListener { finish() }
        }
        val tip = findViewById<TextView>(R.id.tip)
        wire(R.id.tip_start, S("Record"), S("The circle starts or resumes. Two bars pause."), tip)
        wire(R.id.tip_stop, S("Stop"), S("The square finishes the movie and stays on the preview."), tip)
        wire(R.id.tip_exit, S("Exit"), S("Exit saves an open movie, then leaves the app."), tip)
        wire(R.id.tip_zoom, S("Zoom"), S("-- and ++ zoom faster than - and +. The bar shows the zoom."), tip)
        wire(R.id.tip_lens, S("Lens circle"), S("A circle at the edge means another lens."), tip)
        wire(
            R.id.tip_wireless,
            S("Display"),
            S("Display opens the system display settings."),
            tip,
        )
        wire(R.id.tip_manual, S("Full manual"), S("The full manual has the rest of the instructions."), tip)
        findViewById<Button>(R.id.open_manual).apply {
            text = S("Open the manual")
            setOnClickListener { startActivity(Intent(this@HelpActivity, ManualActivity::class.java)) }
        }
    }

    private fun wire(id: Int, label: String, sentence: String, tip: TextView) {
        findViewById<Button>(id).apply {
            text = label
            setOnClickListener { tip.text = sentence }
        }
    }
}
