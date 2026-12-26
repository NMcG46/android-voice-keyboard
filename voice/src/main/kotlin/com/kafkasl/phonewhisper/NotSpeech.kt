package com.kafkasl.phonewhisper

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Tells what a speech service says about a recording apart from what a person said in it. Services answer an
 * almost empty recording with things like "[noise]" or "No speech detected", which must never be typed.
 */
object NotSpeech {
    /** What Google is asked to answer when nobody speaks. Nobody says this, so it can't be mistaken for words. */
    const val MARK = "<<NOBODY_SPOKE>>"

    const val HEARD_NOTHING = "no speech heard"

    private const val SOUNDS = "(?:background |white |inaudible |unintelligible |blank |no )?" +
        "(?:noises?|speech|silen(?:ce|t)|music|audio|sounds?|voice|inaudible|unintelligible|static|applause|laughter|laughs|" +
        "coughs?|coughing|breathing|sighs?|clicks?|clicking|beeps?|nobody spoke)(?: (?:playing|detected|heard|only))?"
    /** A note in the middle of the words. Round brackets are left alone there, since people do write those. */
    private val note = Regex("<+\\s*$SOUNDS\\s*>+|\\[+\\s*$SOUNDS\\s*]+", RegexOption.IGNORE_CASE)
    private val sounds = Regex(SOUNDS)
    private val remark = Regex("(?:there (?:is|was) )?no (?:clear |audible |discernible |detectable |intelligible |human |spoken )?" +
        "(?:speech|audio|words)(?: (?:was |is )?(?:detected|heard|found|present|recognized|available))?" +
        "(?: in (?:the|this) (?:audio|recording|clip|file))?")
    private val spaces = Regex("\\s+")
    private const val VOICE_PER_WORD_MS = 150
    private const val FRAME = 256
    private const val ABOVE_ROOM_DB = 9.0
    private const val FAINTEST_DB = -64.0

    /** [text] without notes such as "[noise]". Blank when it held nothing else. */
    fun strip(text: String): String {
        if (text.none { it in "<[(*_" }) return text
        val plain = plain(text)
        val marked = text.trim().let { it.first() in "<[(*" && it.last() in ">])*." } || '_' in text
        if (marked && (sounds.matches(plain) || remark.matches(plain))) return ""
        val spaced = text.replace(MARK, " ").replace('_', ' ')
        if (!note.containsMatchIn(spaced) && MARK !in text) return text
        return note.replace(text.replace(MARK, " "), " ").replace(spaces, " ").trim()
    }

    /**
     * What was said in [wav], given the service's [answer]. Blank when nobody spoke. A plain "no speech" counts as
     * said only when the recording holds enough of a voice for that many words.
     */
    fun words(answer: String, wav: ByteArray): String {
        val text = strip(answer)
        val plain = plain(text)
        return if (remark.matches(plain) && voicedMs(wav) < VOICE_PER_WORD_MS * plain.split(' ').size) "" else text
    }

    /** [result] for [wav], turned into "nothing heard" when the service only said that nobody spoke. */
    fun check(result: RestResult, wav: ByteArray): RestResult {
        val text = words(result.text ?: return result, wav)
        return if (text.isBlank()) RestResult(null, HEARD_NOTHING) else result.copy(text = text)
    }

    private fun plain(text: String) =
        text.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(spaces, " ")

    /** How much of a recording stands out from the room it was made in. */
    internal fun voicedMs(wav: ByteArray): Int {
        val frames = (wav.size - WAV_HEADER) / 2 / FRAME
        if (frames <= 0) return 0
        val db = DoubleArray(frames) { f ->
            var sum = 0.0
            val from = WAV_HEADER + f * FRAME * 2
            for (i in from until from + FRAME * 2 step 2) {
                val v = (wav[i + 1].toInt() shl 8) or (wav[i].toInt() and 0xFF)
                sum += v.toDouble() * v
            }
            20 * log10((sqrt(sum / FRAME) / 32768).coerceAtLeast(1e-6))
        }
        val room = db.sortedArray()[frames / 10]
        return db.count { it > room + ABOVE_ROOM_DB && it > FAINTEST_DB } * FRAME / 16
    }

    private const val WAV_HEADER = 44
}
