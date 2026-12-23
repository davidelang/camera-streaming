package com.davidlang.cameracast

import android.os.Bundle
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar

class LicensesActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_licenses)
        padForSystemBars(findViewById(R.id.app_bar), findViewById(R.id.content))
        findViewById<MaterialToolbar>(R.id.close).apply {
            title = S("Licenses")
            navigationContentDescription = S("Close")
            setNavigationOnClickListener { finish() }
        }
        val license = assets.open("apache-2.0.txt").bufferedReader().use { it.readText() }
        val libusb = assets.open("libusb-lgpl-2.1.txt").bufferedReader().use { it.readText() }
        val libuvc = assets.open("libuvc-bsd.txt").bufferedReader().use { it.readText() }
        val kite = assets.open("kite-lgpl-3.0.txt").bufferedReader().use { it.readText() }
        findViewById<TextView>(R.id.body).text = S(
            "CameraX and AndroidX are under the Apache License, Version 2.0.",
        ) + "\n\n" + license + "\n\n" + S(
            "libusb is under the GNU Lesser General Public License, version 2.1.",
        ) + "\n\n" + libusb + "\n\n" + S(
            "libuvc is under the BSD license.",
        ) + "\n\n" + libuvc + "\n\n" + S(
            "Kite is the AirPlay sender. It is under the GNU Lesser General Public License, version 3.",
        ) + "\n\n" + kite
    }
}
