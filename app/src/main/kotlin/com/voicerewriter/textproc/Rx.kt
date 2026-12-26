package com.voicerewriter.textproc

import java.util.concurrent.ConcurrentHashMap

private val built = ConcurrentHashMap<String, Regex>()

/** The same as `Regex(...)`, but built only once. Building one costs far more than using it on a message. */
internal fun rx(pattern: String, option: RegexOption? = null): Regex {
    val key = if (option == null) pattern else "$option $pattern"
    return built.getOrPut(key) { if (option == null) Regex(pattern) else Regex(pattern, option) }
}
