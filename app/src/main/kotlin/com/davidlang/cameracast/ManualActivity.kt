package com.davidlang.cameracast

import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

class ManualActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_manual)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        padForSystemBars(findViewById(R.id.screen))
        val close = findViewById<Button>(R.id.close)
        close.text = S("Close")
        close.setOnClickListener { finish() }
        val body = findViewById<TextView>(R.id.body)
        val text = assets.open("manual.md").bufferedReader().use { it.readText() }
        body.text = renderManual(text)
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

private const val MANUAL_TITLE = 0
private const val MANUAL_SECTION = 1
private const val MANUAL_LIST = 2
private const val MANUAL_PARAGRAPH = 3

/** Headings, paragraphs, and lists. The raw hashes are not shown. */
fun renderManual(source: String): CharSequence {
    val out = SpannableStringBuilder()
    var previous = -1
    fun appendBlock(text: String, kind: Int) {
        if (out.isNotEmpty()) {
            out.append(if (previous == MANUAL_LIST && kind == MANUAL_LIST) "\n" else "\n\n")
        }
        val start = out.length
        if (kind == MANUAL_LIST) out.append("• ")
        out.append(text)
        val end = out.length
        if (kind == MANUAL_TITLE || kind == MANUAL_SECTION) {
            out.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val scale = if (kind == MANUAL_TITLE) 1.6f else 1.25f
            out.setSpan(RelativeSizeSpan(scale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        previous = kind
    }
    for (raw in source.split('\n')) {
        val line = raw.trimEnd()
        when {
            line.startsWith("## ") -> appendBlock(line.removePrefix("## "), MANUAL_SECTION)
            line.startsWith("# ") -> appendBlock(line.removePrefix("# "), MANUAL_TITLE)
            line.startsWith("- ") -> appendBlock(line.removePrefix("- "), MANUAL_LIST)
            line.isBlank() -> Unit
            else -> appendBlock(line, MANUAL_PARAGRAPH)
        }
    }
    return out
}
