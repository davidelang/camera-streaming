package com.davidlang.cameracast

import java.util.Locale

/** English sentence with format arguments applied. No locale catalog. */
fun S(sentence: String, vararg args: Any?): String {
    if (args.isEmpty()) return sentence
    val safe = Array(args.size) { args[it] ?: "" }
    return String.format(Locale.US, sentence, *safe)
}
