package com.kafkasl.phonewhisper

import android.content.SharedPreferences
import com.voicerewriter.textproc.EndMark
import com.voicerewriter.textproc.Excitement
import com.voicerewriter.textproc.TextProcessor
import com.voicerewriter.textproc.VocabCorrector
import com.voicerewriter.textproc.VocabEntry

/** User-tunable dictation behaviour: word list, style note, blocked apps and limits. */
object DictationPrefs {
    const val KEY_WORDS = "words_to_recognize"
    const val KEY_STYLE = "style_note"
    const val KEY_BLOCKED_APPS = "blocked_apps"
    const val KEY_MAX_SECONDS = "max_seconds"
    private const val KEY_OLD_START_TONE = "start_tone"
    const val KEY_START_SOUND = "start_sound"
    const val KEY_LIVE_TYPING = "live_typing"
    const val KEY_TRIGGER = "bubble_trigger"
    const val KEY_ALWAYS_SHOW = "bubble_everywhere"
    const val KEY_READ_CHAT = "read_chat"
    const val KEY_FOCUS_VOICE = "focus_voice"
    const val DEFAULT_MAX_SECONDS = 120

    /** How pressing the bubble starts and stops the microphone. */
    enum class Trigger(val label: String) {
        BOTH("Hold to talk, or tap on and off"),
        HOLD("Hold to talk only"),
        TAP("Tap on, tap off only")
    }

    fun trigger(prefs: SharedPreferences): Trigger =
        prefs.getString(KEY_TRIGGER, null).let { saved -> Trigger.entries.firstOrNull { it.name == saved } } ?: Trigger.BOTH

    fun startSound(prefs: SharedPreferences): StartSound {
        val saved = prefs.getString(KEY_START_SOUND, null)
        return StartSound.entries.firstOrNull { it.name == saved }
            // Version 1.5 only had an on and off switch.
            ?: if (prefs.getBoolean(KEY_OLD_START_TONE, true)) StartSound.KALIMBA else StartSound.OFF
    }

    fun liveTyping(prefs: SharedPreferences) = prefs.getBoolean(KEY_LIVE_TYPING, true)
    /** Sends the words on screen along for context. Off until the person turns it on, because they include other people's. */
    fun readChat(prefs: SharedPreferences) = prefs.getBoolean(KEY_READ_CHAT, false)
    fun focusVoice(prefs: SharedPreferences) = prefs.getBoolean(KEY_FOCUS_VOICE, true)
    fun alwaysShow(prefs: SharedPreferences) = prefs.getBoolean(KEY_ALWAYS_SHOW, false)

    /** The person's own list, and then what the app learned from their fixes. */
    fun words(prefs: SharedPreferences): List<VocabEntry> {
        val own = ownWords(prefs)
        return own + Learner.entries(prefs).filter { l -> own.none { it.canonical.equals(l.canonical, true) } }
    }

    fun ownWords(prefs: SharedPreferences): List<VocabEntry> = parseWords(prefs.getString(KEY_WORDS, "").orEmpty())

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
    private const val SHORT_WORDS = 25
    /** Words that may be a filler, a change of mind, or a spoken instruction. */
    private val cues = Regex(
        "\\b(um+|uh+|erm?|hmm+|mm+|ah|oh|like|so|well|you know|i mean|i guess|actually|basically|literally|sorry|wait|" +
            "scratch|strike|delete|no|nope|not|rather|instead|make (that|it)|change|correction|kind of|sort of|" +
            "new (line|paragraph)|next line|bullet|comma|period|dot|dash|colon|quote|question mark|exclamation|" +
            "first|second|third|one|two)\\b", RegexOption.IGNORE_CASE)
    private val repeated = Regex("\\b([\\w']+)[\\s,.]+\\1\\b", RegexOption.IGNORE_CASE)

    /**
     * True for a short, tidy sentence that cleanup would hand back unchanged, so asking Google again would only
     * cost time. When in doubt it says false. [offline] is what the phone's own rules made of [raw].
     */
    fun isAlreadyClean(raw: String, offline: String, style: String, language: String): Boolean {
        val text = raw.trim()
        return style.isBlank() && language.lowercase().let { it.isEmpty() || it == "auto" || it.startsWith("en") } &&
            lively(text, style) == offline.trim() && text.all { it.code < 128 || it in "\u2018\u2019\u201C\u201D" } &&
            text.isNotEmpty() && !text.first().isLowerCase() && text.last() in ".?!" &&
            text.split(Regex("\\s+")).size <= SHORT_WORDS &&
            !cues.containsMatchIn(text) && !repeated.containsMatchIn(text)
    }

    /** Rule-based cleanup that never leaves the phone. [punctuate] is for the speech model on the phone, which often leaves the last mark out. */
    fun offline(raw: String, words: List<VocabEntry>, punctuate: Boolean = false, style: String = ""): String {
        val cleaned = TextProcessor.process(VocabCorrector.correct(raw, words))
        val fixed = VocabCorrector.correct(cleaned, words).ifBlank { raw }
        return lively(if (punctuate) EndMark.add(fixed) else fixed, style)
    }

    /** "Wow, nice job!" instead of a period. Someone who wrote about exclamation points in their style note has their own rule. */
    fun lively(text: String, style: String) = if (style.contains("exclamation", ignoreCase = true)) text else Excitement.add(text)

    fun prompt(base: String, words: List<VocabEntry>, style: String): String = buildString {
        append(base)
        append("\nKeep the speaker's own words, tone and level of formality. Do not rewrite for style.")
        append("\nEnd a sentence with an exclamation point when its words are clearly excited, praising or celebrating, as in \"Wow, nice job!\" ")
        append("or \"That's awesome!\". Plain statements keep their period.")
        if (words.isNotEmpty()) {
            append("\n\nNames and terms the speaker sometimes uses. Only when the transcript contains something that sounds like one ")
            append("and it fits the sentence, use this exact spelling:")
            for (w in words) {
                append("\n- ").append(w.canonical)
                if (w.aliases.isNotEmpty()) append(" (often misheard as: ").append(w.aliases.joinToString(", ")).append(")")
            }
        }
        if (style.isNotBlank()) append("\n\nThe speaker's writing style, for punctuation and capitals only. Never copy words from this note: ").append(style)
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
