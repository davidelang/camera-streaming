package com.davidlang.cameracast

import android.content.Context
import java.util.Locale

internal object AppStrings {
    private var app: Context? = null

    fun install(context: Context) {
        app = context.applicationContext
    }

    fun peek(): Context? = app
}

private val FORMAT = Regex("%(?:\\d+\\$)?[-#+0]*\\d*(?:\\.\\d+)?[bBhHsScCdoxXeEfgGaAn%]")

/** False when any % is not %% or a printf conversion. */
private fun sentenceFormats(sentence: String): Boolean {
    var i = 0
    while (i < sentence.length) {
        if (sentence[i] != '%') {
            i++
            continue
        }
        val match = FORMAT.find(sentence, i) ?: return false
        if (match.range.first != i) return false
        i = match.range.last + 1
    }
    return true
}

/** English sentence, or the installed locale's string when the catalog has an id. */
fun S(sentence: String, vararg args: Any?): String {
    val id = I18nSentences.id(sentence)
    val ctx = AppStrings.peek()
    if (id != 0 && ctx != null) {
        if (args.isNotEmpty() && sentenceFormats(sentence)) {
            val safe = Array(args.size) { args[it] ?: "" }
            return ctx.getString(id, *safe)
        }
        return ctx.getString(id)
    }
    if (args.isEmpty()) return sentence
    val safe = Array(args.size) { args[it] ?: "" }
    return String.format(Locale.US, sentence, *safe)
}
