package com.kafkasl.phonewhisper

import com.voicerewriter.textproc.VocabCorrector

/**
 * Checks that cleaned-up text only holds what was said. Cleanup may drop words, fix how they are spelled and
 * swap a misheard word for one that sounds like it. It may never add a word of its own.
 */
object Faithful {
    private const val LONG_MESSAGE = 25
    private val word = Regex("[\\p{L}\\p{N}]+(?:['\\u2019][\\p{L}\\p{N}]+)*")
    private val small = setOf("a", "an", "the", "to", "of", "is", "are", "am", "and", "in", "on", "at", "for", "it", "be", "that", "i")
    private val numbers = Regex("\\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\\w+teen|twenty|thirty|" +
        "forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|million|first|second|third|half|quarter|noon|midnight|\\w*\\d\\w*)\\b")
    private val changedMind = Regex("\\b(scratch|sorry|no|actually|wait|i mean|rather|instead|correction|delete|never mind)\\b")
    private val spokenForms = mapOf("gonna" to "going to", "wanna" to "want to", "gotta" to "got to", "kinda" to "kind of",
        "gimme" to "give me", "lemme" to "let me", "cuz" to "because", "cause" to "because", "ok" to "okay", "okay" to "ok",
        "percent" to "", "dollars" to "")

    private fun words(text: String) = word.findAll(text.lowercase()).map { it.value.replace("'", "").replace("\u2019", "") }.toList()

    /** Words in [cleaned] that nobody said. [names] and [context] hold words that may replace a misheard one. */
    fun added(raw: String, cleaned: String, names: List<String> = emptyList(), context: String = ""): List<String> {
        val said = words(raw).toMutableList()
        spokenForms.forEach { (from, to) -> if (from in said) said += words(to) }
        val all = said.toList()
        val joined = all.zipWithNext { a, b -> a + b }.toSet()
        val hasNumber = numbers.containsMatchIn(raw.lowercase())
        val output = words(cleaned)
        val missing = output.filterNot { said.remove(it) }
        val known = names.flatMap(::words).toSet() + words(context)
        var smallLeft = 1 + output.size / 15
        return missing.filterNot { w ->
            when {
                w in joined || all.any { it.startsWith(w) && it.removePrefix(w) in output } -> true
                w.any { it.isDigit() } && hasNumber -> true
                else -> {
                    val twin = said.firstOrNull { alike(it, w) } ?: said.firstOrNull { w in known && w.length > 2 && it !in small && close(it, w) }
                    if (twin != null) said.remove(twin) else w in small && smallLeft-- > 0
                }
            }
        }
    }

    fun isFaithful(raw: String, cleaned: String, names: List<String> = emptyList(), context: String = ""): Boolean {
        val before = words(raw).size
        val left = words(cleaned).size
        // Taking back a few words is normal. Half of a long message going missing never is.
        val lost = before >= LONG_MESSAGE && left < before * 0.6 ||
            before >= 10 && left < before * 0.4 && !changedMind.containsMatchIn(raw.lowercase())
        return !lost && added(raw, cleaned, names, context).isEmpty()
    }

    /** The same word in another form, or two words that sound alike. */
    private fun alike(a: String, b: String): Boolean {
        val (short, long) = if (a.length <= b.length) a to b else b to a
        if (short.length >= 2 && long.startsWith(short) && long.length - short.length <= 3) return true
        if (short.length < 3) return false
        val apart = distance(a, b)
        return apart <= maxOf(1, long.length / 4) || VocabCorrector.soundex(a) == VocabCorrector.soundex(b) && apart <= long.length / 2
    }

    /** Looser, for a word that is on the person's list or already part of the conversation. */
    private fun close(a: String, b: String) = a.first() == b.first() || distance(a, b) <= maxOf(a.length, b.length) / 2

    internal fun distance(a: String, b: String): Int {
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var corner = row[0]
            row[0] = i
            for (j in 1..b.length) {
                val above = row[j]
                row[j] = minOf(above + 1, row[j - 1] + 1, corner + if (a[i - 1] == b[j - 1]) 0 else 1)
                corner = above
            }
        }
        return row[b.length]
    }
}

/** What the person dictated lately in each app. Kept in memory for a few minutes, and never saved. */
object RecentWords {
    private const val KEEP_MS = 10 * 60 * 1000L
    private class Said(val app: String, val text: String, val at: Long)
    private val said = ArrayDeque<Said>()

    @Synchronized fun add(app: String, text: String, now: Long = System.currentTimeMillis()) {
        said.addLast(Said(app, text.take(300), now))
        while (said.size > 12) said.removeFirst()
    }

    @Synchronized fun of(app: String, now: Long = System.currentTimeMillis()): List<String> {
        said.removeAll { now - it.at > KEEP_MS }
        return said.filter { it.app == app }.takeLast(3).map { it.text }
    }
}
