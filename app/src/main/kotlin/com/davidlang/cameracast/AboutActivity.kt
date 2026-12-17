package com.davidlang.cameracast

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton

class AboutActivity : AppCompatActivity() {
    private var tips: TipSection? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_about)
        padForSystemBars(findViewById(R.id.app_bar), findViewById(R.id.content))
        findViewById<MaterialToolbar>(R.id.close).apply {
            title = S("About")
            navigationContentDescription = S("Close")
            setNavigationOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.app_name).text = S("Camera Cast")
        findViewById<TextView>(R.id.version).text = S("Version %1\$s", versionName())
        findViewById<MaterialButton>(R.id.licenses).apply {
            text = S("Licenses")
            setOnClickListener { startActivity(Intent(this@AboutActivity, LicensesActivity::class.java)) }
        }
        findViewById<MaterialButton>(R.id.manual).apply {
            text = S("Manual")
            setOnClickListener { startActivity(Intent(this@AboutActivity, ManualActivity::class.java)) }
        }
        // Optional tips (DESIGN F32, F33): Play Billing in the Play build, PayPal and Zelle
        // elsewhere. Each store flavor's TipSection decides whether the section shows.
        findViewById<TextView>(R.id.tip_heading).text = TipText.heading()
        findViewById<TextView>(R.id.tip_body).text = TipText.body()
        tips = TipSection(this)
    }

    override fun onDestroy() {
        tips?.destroy()
        tips = null
        super.onDestroy()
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
