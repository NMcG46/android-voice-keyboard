package com.voicerewriter.textproc

/**
 * Resolves spoken changes of mind, keeping only the last choice. Taking out words that were meant is far worse than
 * leaving in a slip, so whenever it isn't clear, everything stays:
 *
 *  1. **Commands** ("scratch that", "let me rephrase") in a clause of their own discard everything before them.
 *  2. **Swaps** ("Tuesday, no wait, Thursday") need the same kind of thing on both sides.
 *  3. **Repairs** ("send it to mark, I mean john") replace the last bit, never a whole sentence that says something else.
 */
object SelfCorrectionDetector {

    /** Commands: when they form their own clause, everything before them goes. */
    private val restartMarkers = listOf("let me start over", "let me rephrase", "scratch all that", "scratch that")

    /** A digit, time or small number word. */
    private const val VAL =
        "(?:\\d+(?::\\d+)?(?:\\s?[ap]\\.?m\\.?)?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"
    private const val DAY = "(?:(?:next |this |on )?(?:mon|tues|wednes|thurs|fri|satur|sun)day(?: (?:morning|afternoon|evening|night))?|today|tonight|tomorrow(?: (?:morning|afternoon|evening|night))?)"
    private const val MONTH = "(?:january|february|april|june|july|august|september|october|november|december)"
    private const val PART = "(?:the )?(?:morning|afternoon|evening)"
    private const val NUMBER = "$VAL(?: ?o'clock)?"

    /** These only ever take something back. */
    private const val SURE = "no,? wait|wait,? no|no,? i mean|no,? make (?:that|it)|make that|or rather|i mean|i meant|scratch that"
    /** These also start sentences of their own: "I can't do Monday. Sorry, Tuesday is bad too." */
    private const val UNSURE = "no,? actually|actually,? no|no,? sorry|sorry,? no|or actually|well,? actually|actually|sorry|no"

    /** One thing changed for another of its kind: "Tuesday, no wait, Thursday", "at 2 actually 3". */
    private val swaps = listOf(DAY, MONTH, PART, NUMBER).map {
        rx("(?<![\\w$'-])(?<!\\d[.:,])($it)([\\s,.…]+)(?:(?:oh|uh|um),? )*(?:($SURE)|($UNSURE))([\\s,.…]+)(?:(?:on|at|in|to|it's) )?($it)(?!\\w)", RegexOption.IGNORE_CASE)
    }
    private val sentenceEnd = rx("^(?: at $NUMBER)?\\s*(?:[.!?…]+(?:\\s|$)|$)", RegexOption.IGNORE_CASE)
    private val negated = rx("(?:\\b(?:not|never|cannot|no(?!,)|cancel|except)\\b|n't\\b)", RegexOption.IGNORE_CASE)

    private fun swap(text: String, pattern: Regex): String {
        var t = text
        var from = 0
        while (true) {
            val m = pattern.find(t, from) ?: return t
            val was = m.groups[1]!!
            if (!isChange(t, m)) { from = was.range.last + 1; continue }
            t = t.substring(0, was.range.first) + keepCase(was.value, m.groupValues[6]) + t.substring(m.range.last + 1)
            from = 0
        }
    }

    /** Whether the first one was really taken back, rather than both being meant. */
    private fun isChange(t: String, m: MatchResult): Boolean {
        val before = t.substring(0, m.range.first)
        // "I can't do Monday, make that Tuesday" doesn't mean "I can't do Tuesday".
        if (negated.containsMatchIn(before.substring(before.indexOfLast { it in ".!?\n" } + 1))) return false
        val (gap, gap2) = m.groupValues[2] to m.groupValues[5]
        fun isStop(s: String) = '.' in s && ".." !in s
        val ends = sentenceEnd.containsMatchIn(t.substring(m.range.last + 1))
        val stop = isStop(gap) || isStop(gap2)
        if (m.groups[3] != null) return ends || !stop
        val now = m.groupValues[6]
        val word = m.groupValues[4].lowercase()
        // "I invited two, no one came."
        if (word.endsWith("no") && now.equals("one", true)) return false
        if (stop) return false
        val isNumber = now.first().isDigit() || now.lowercase().removeSuffix("o'clock").trim() in smallNumbers
        // Speech without any commas: "at 2 actually 3". Days in a row are too often both meant.
        if (gap.isBlank()) return isNumber && (ends || word == "actually")
        return ends
    }

    private val smallNumbers = setOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")

    /** Words that replace a bit that was just said. They count only after a comma or other break, as in "to mark, I mean john". */
    private enum class Trust {
        /** Takes back the last word or two, or everything since the same word came before. */
        SLIP,
        /** Only when the same word starts both: "let's do pizza, no wait, let's do tacos". */
        SAME_START,
        /** Often just part of the sentence: only a short "to mark, sorry, to john". */
        HARDLY,
    }
    private val inlineMarkers = listOf(
        "oops i meant" to Trust.SLIP, "i meant" to Trust.SLIP, "i mean" to Trust.SLIP, "or rather" to Trust.SLIP,
        "no wait" to Trust.SAME_START, "wait no" to Trust.SAME_START, "actually no" to Trust.SAME_START,
        "on second thought" to Trust.SAME_START, "make that" to Trust.SAME_START,
        "actually" to Trust.HARDLY, "sorry" to Trust.HARDLY,
    )
    private val smallWords = setOf("to", "at", "in", "on", "for", "from", "with", "by")

    /** Filler lead-ins that may sit between a clause break and a restart marker. */
    private val leadIns = setOf("oh", "uh", "um", "erm", "well", "so", "sorry", "hmm", "hm", "oops")

    fun detectAndResolve(text: String): String {
        if (text.isEmpty()) return text
        var t = text
        for (pattern in swaps) t = swap(t, pattern)
        t = resolveStandaloneRestarts(t)
        t = splitIntoSentences(t).joinToString(" ") { resolveInline(it) }
        return t.trim()
    }

    /** "On Tuesday no Thursday" keeps the "on" that only the first one had. */
    private fun keepCase(was: String, now: String): String {
        val lead = listOf("next ", "this ", "on ", "the ").firstOrNull { was.startsWith(it, true) } ?: return now
        return if (listOf("next ", "this ", "on ", "the ", "to").any { now.startsWith(it, true) }) now else was.take(lead.length) + now
    }

    // ---- standalone restarts ----

    /**
     * If a restart marker appears as its own clause (preceded by a clause break or
     * only filler lead-ins) with content after it, drop the prefix. We take the
     * LAST such marker so chained restarts collapse to the final intent.
     */
    private fun resolveStandaloneRestarts(text: String): String {
        var result = text
        var changed = true
        // Re-scan after each cut so "a, scratch that, b, no no, c" -> "c".
        while (changed) {
            changed = false
            var best = -1
            var bestEnd = -1
            for (marker in restartMarkers) {
                if (!result.contains(marker, ignoreCase = true)) continue
                val regex = rx("\\b${Regex.escape(marker)}\\b", RegexOption.IGNORE_CASE)
                for (m in regex.findAll(result)) {
                    if (!isClauseStart(result, m.range.first)) continue
                    val after = result.substring(m.range.last + 1)
                        .trimStart(' ', ',', '.', '!', '?', ';', ':')
                    if (after.isBlank()) continue // nothing to keep -> not a restart
                    if (m.range.first >= best) { best = m.range.first; bestEnd = m.range.last }
                }
            }
            if (best >= 0) {
                result = result.substring(bestEnd + 1)
                    .trimStart(' ', ',', '.', '!', '?', ';', ':')
                    .trim()
                changed = true
            }
        }
        return result
    }

    /** True if the position is the start of a clause (text start, after punctuation, or only lead-ins before it). */
    private fun isClauseStart(text: String, index: Int): Boolean {
        val prefix = text.substring(0, index).trimEnd()
        if (prefix.isEmpty()) return true
        if (prefix.last() in ",.!?;:") return true
        // Allow a short run of filler lead-ins after the last clause break.
        val lastBreak = prefix.indexOfLast { it in ",.!?;:" }
        val tail = prefix.substring(lastBreak + 1).trim()
        if (tail.isEmpty()) return true
        return tail.split(rx("\\s+")).all { leadIns.contains(it.lowercase()) }
    }

    // ---- inline repairs ----

    private fun resolveInline(sentence: String): String {
        val words = sentence.split(rx("\\s+")).filter { it.isNotEmpty() }
        if (words.size < 3) return sentence
        val plain = words.map { it.lowercase().trim(',', '.', '!', '?', ';', ':', '…') }

        // The last marker that follows a break, and the longest one if two start there.
        var at = -1
        var length = 0
        var trust = Trust.HARDLY
        for ((phrase, level) in inlineMarkers) {
            val parts = phrase.split(" ")
            for (i in 1..words.size - parts.size) {
                if (words[i - 1].last() !in ",.;:…" || plain.subList(i, i + parts.size) != parts) continue
                if (i > at || i == at && parts.size > length) { at = i; length = parts.size; trust = level }
            }
        }
        if (at < 0) return sentence

        val before = words.subList(0, at)
        val after = words.subList(at + length, words.size)
        // "...john, I mean" just drops the dangling marker.
        if (after.isEmpty()) return if (trust == Trust.SLIP) before.joinToString(" ").trimEnd(',') else sentence

        val same = plain.subList(0, at).lastIndexOf(plain[at + length])
        val back = at - same
        val from = when {
            same >= 0 && trust == Trust.HARDLY -> if (plain[same] in smallWords && back <= 3 && after.size <= 2) same else return sentence
            // What is taken back shouldn't be much longer than what takes its place.
            same >= 0 && back <= after.size + 2 -> same
            trust == Trust.SLIP && after.size <= 2 && plain[at + length] !in clauseStarters -> at - 1
            else -> return sentence
        }
        val kept = words.subList(0, from) + after
        return kept.joinToString(" ").let { if (from == 0) it.replaceFirstChar { c -> if (words[0][0].isUpperCase()) c.uppercaseChar() else c } else it }
    }

    /** Words that begin something new rather than put right the last word. */
    private val clauseStarters = setOf(
        "i", "i'm", "i've", "i'd", "i'll", "it", "it's", "we", "we're", "we've", "we'd", "we'll",
        "you", "you're", "you've", "you'd", "you'll", "he", "he's", "she", "she's", "they", "they're",
        "there", "here", "let's", "please", "that", "that's", "this", "who", "what", "why", "how", "come", "not", "if",
        "seriously", "really", "honestly", "obviously", "maybe", "yes", "yeah", "no", "whatever",
    )

    // ---- sentence splitting ----

    private fun splitIntoSentences(text: String): List<String> {
        // Split only on a terminator followed by whitespace, so mid-token dots stay
        // intact: "fast.ai", "resume.pdf", "3.14" are NOT sentence boundaries.
        return text.split(rx("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
    }
}
