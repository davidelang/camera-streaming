package com.davidlang.cameracast

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        padForSystemBars(findViewById(R.id.screen))
        findViewById<Button>(R.id.close).apply {
            text = S("Close")
            setOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.app_name).text = S("Camera Cast")
        findViewById<TextView>(R.id.version).text = S("Version %1\$s", versionName())
        findViewById<Button>(R.id.licenses).apply {
            text = S("Licenses")
            setOnClickListener { startActivity(Intent(this@AboutActivity, LicensesActivity::class.java)) }
        }
        findViewById<Button>(R.id.manual).apply {
            text = S("Manual")
            setOnClickListener { startActivity(Intent(this@AboutActivity, ManualActivity::class.java)) }
        }
    }

    private fun versionName(): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            info.versionName ?: ""
        } catch (_: Exception) {
            ""
        }
    }
}
