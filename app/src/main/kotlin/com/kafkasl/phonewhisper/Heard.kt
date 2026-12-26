package com.kafkasl.phonewhisper

import kotlin.math.abs

/** Makes sure nothing that was heard goes missing when the finished text turns out shorter than the live words. */
object Heard {
    private const val MATCH = 3
    /** A finished text with less than this share of the live words isn't the whole of it. */
    private const val WHOLE = 0.7

    /** By hand, because this goes through everything said so far each time a few more words arrive. */
    fun wordsOf(text: String): List<String> {
        val words = ArrayList<String>(text.length / 5 + 1)
        var from = -1
        for (i in text.indices) {
            if (text[i].isWhitespace()) {
                if (from >= 0) words += text.substring(from, i)
                from = -1
            } else if (from < 0) from = i
        }
        if (from >= 0) words += text.substring(from)
        return words
    }
    private fun plain(word: String) = word.lowercase().filter { it.isLetterOrDigit() }

    /**
     * [final] as it is when it covers what was [heard]. When it stops early, the rest of the live words follow it.
     * When the two don't fit together and [final] is much shorter, the live words win.
     */
    fun whole(final: String, heard: String): String {
        val done = wordsOf(final)
        val live = wordsOf(heard)
        if (done.isEmpty()) return heard.trim()
        if (live.size < done.size + 2) return final.trim()
        for (n in minOf(MATCH, done.size) downTo 1) {
            // One or two words only say where the text stopped when everything before them is short too.
            if (n < MATCH && done.size > n) break
            val end = done.takeLast(n).map(::plain)
            val at = (0..live.size - n).filter { i -> end.indices.all { plain(live[i + it]) == end[it] } }
                .map { it + n }.minByOrNull { abs(it - done.size) } ?: continue
            if (abs(at - done.size) <= maxOf(4, done.size / 5))
                return if (at + 2 <= live.size) "${final.trim()} ${live.drop(at).joinToString(" ")}" else final.trim()
        }
        return if (done.size < live.size * WHOLE) heard.trim() else final.trim()
    }

    /** True when a running guess starts over with a few words after a long one, which would drop the long one. */
    fun startedOver(before: String, now: String): Boolean {
        val old = wordsOf(before).map(::plain)
        val new = wordsOf(now).map(::plain)
        return old.size >= 6 && new.size < old.size / 2 && new != old.take(new.size)
    }
}
