package com.kafkasl.phonewhisper

import android.content.SharedPreferences
import com.voicerewriter.textproc.TextProcessor
import com.voicerewriter.textproc.VocabCorrector
import com.voicerewriter.textproc.VocabEntry

/** User-tunable dictation behaviour: word list, style note, blocked apps and limits. */
object DictationPrefs {
    const val KEY_WORDS = "words_to_recognize"
    const val KEY_STYLE = "style_note"
    const val KEY_BLOCKED_APPS = "blocked_apps"
    const val KEY_MAX_SECONDS = "max_seconds"
    const val DEFAULT_MAX_SECONDS = 120

    fun words(prefs: SharedPreferences): List<VocabEntry> =
        parseWords(prefs.getString(KEY_WORDS, "").orEmpty())

    fun style(prefs: SharedPreferences): String = prefs.getString(KEY_STYLE, "").orEmpty().trim()

    fun blockedApps(prefs: SharedPreferences): Set<String> =
        prefs.getStringSet(KEY_BLOCKED_APPS, emptySet()).orEmpty()

    fun maxSeconds(prefs: SharedPreferences): Int =
        parseMaxSeconds(prefs.getString(KEY_MAX_SECONDS, null))

    internal fun parseMaxSeconds(value: String?): Int =
        value?.trim()?.toIntOrNull()?.coerceIn(10, 600) ?: DEFAULT_MAX_SECONDS

    /** One entry per line: `Name` or `Name = misheard one, misheard two`. */
    internal fun parseWords(text: String): List<VocabEntry> = text.lines().mapNotNull { line ->
        val name = line.substringBefore('=').trim()
        if (name.isEmpty()) return@mapNotNull null
        val aliases = line.substringAfter('=', "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        VocabEntry(name, aliases)
    }
}

object Cleanup {
    /** Rule-based cleanup that never leaves the phone. */
    fun offline(raw: String, words: List<VocabEntry>): String {
        val cleaned = TextProcessor.process(VocabCorrector.correct(raw, words))
        return VocabCorrector.correct(cleaned, words).ifBlank { raw }
    }

    fun prompt(base: String, words: List<VocabEntry>, style: String): String = buildString {
        append(base)
        append("\nKeep the speaker's own words, tone and level of formality. Do not rewrite for style.")
        if (words.isNotEmpty()) {
            append("\n\nNames and terms the speaker uses. When the transcript contains something that sounds like one ")
            append("and it fits the sentence, use this exact spelling:")
            for (w in words) {
                append("\n- ").append(w.canonical)
                if (w.aliases.isNotEmpty()) append(" (often misheard as: ").append(w.aliases.joinToString(", ")).append(")")
            }
        }
        if (style.isNotBlank()) append("\n\nThe speaker's writing style: ").append(style)
    }

    /** Adds a space when dictation continues straight after existing text. */
    fun withLeadingSpace(existing: CharSequence?, cursor: Int, text: String): String {
        if (existing.isNullOrEmpty() || text.isEmpty()) return text
        val at = if (cursor in 0..existing.length) cursor else existing.length
        if (at == 0) return text
        val before = existing[at - 1]
        val first = text.first()
        return if (before.isWhitespace() || before in "([{\"'/@#" || first.isWhitespace() || first in ".,!?;:)") text
        else " $text"
    }
}
