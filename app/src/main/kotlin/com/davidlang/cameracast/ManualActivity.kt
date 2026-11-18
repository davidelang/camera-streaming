package com.davidlang.cameracast

import android.os.Bundle
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

class ManualActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_manual)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        val close = findViewById<Button>(R.id.close)
        close.text = S("Close")
        close.setOnClickListener { finish() }
        val body = findViewById<TextView>(R.id.body)
        val text = assets.open("manual.md").bufferedReader().use { it.readText() }
        body.text = text
        if (intent.getBooleanExtra(EXTRA_ABOUT, false)) {
            body.post {
                val index = body.text.indexOf("About")
                val layout = body.layout
                if (index >= 0 && layout != null) {
                    val line = layout.getLineForOffset(index)
                    (body.parent as ScrollView).scrollTo(0, layout.getLineTop(line))
                }
            }
        }
    }

    override fun finish() {
        SettingsStore(this).manualSeen = true
        super.finish()
    }

    companion object {
        const val EXTRA_ABOUT = "about"
    }
}
