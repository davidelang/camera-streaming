package com.davidlang.cameracast

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

class LicensesActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_licenses)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        padForSystemBars(findViewById(R.id.screen))
        findViewById<Button>(R.id.close).apply {
            text = S("Close")
            setOnClickListener { finish() }
        }
        val license = assets.open("apache-2.0.txt").bufferedReader().use { it.readText() }
        findViewById<TextView>(R.id.body).text = S(
            "CameraX and AndroidX are under the Apache License, Version 2.0.",
        ) + "\n\n" + license
    }
}
