package com.voicerewriter.textproc

/** Takes out words said twice in a row and starts that were begun again: "can you can you send" becomes "can you send". */
object Stutter {
    private const val LONGEST = 5
    /** Said twice on purpose, or for good grammar. */
    private val meant = setOf("very", "really", "so", "too", "no", "yes", "yeah", "yep", "ha", "haha", "bye", "ok", "okay", "hey", "please", "had", "that",
        "much", "many", "more", "way", "far", "long", "super", "again", "now", "wait", "go", "up", "never", "knock", "there", "well", "hear", "same",
        "night", "big", "little", "old", "right", "thanks", "sorry", "blah", "choo", "chop", "tut", "is", "do", "you", "her", "hi", "hello", "congrats", "love", "good")

    private val numbers = setOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "oh", "double")
    /** Always a capital, so it says nothing about names. */
    private val first = rx("i(?:'\\w+)?")

    fun remove(text: String): String = if ('\n' in text) text.split("\n").joinToString("\n", transform = ::line) else line(text)

    private fun line(text: String): String {
        val words = text.split(' ').filter { it.isNotEmpty() }.toMutableList()
        val plain = words.mapTo(mutableListOf()) { w -> w.lowercase().trim(',', '-', '…') }
        var changed = false
        var i = 0
        while (i < words.size) {
            var cut = 0
            for (n in minOf(LONGEST, (words.size - i) / 2) downTo 1) if (again(words, plain, i, n)) { cut = n; break }
            if (cut == 0) { i++; continue }
            // The second time stays, with the capital of the first.
            if (words[i].first().isUpperCase() && words[i + cut].first().isLowerCase()) words[i + cut] = words[i + cut].replaceFirstChar { it.uppercase() }
            repeat(cut) { words.removeAt(i); plain.removeAt(i) }
            changed = true
        }
        return if (changed) words.joinToString(" ") else text
    }

    private fun again(words: List<String>, plain: List<String>, at: Int, n: Int): Boolean {
        // A full stop, question mark or digit inside means it was said on purpose, such as a phone number.
        for (k in 0 until n) {
            val w = plain[at + k]
            if (w.isEmpty() || w != plain[at + n + k] || w in numbers || w.any { !it.isLetter() && it != '\'' }) return false
        }
        // Names that are said twice: Walla Walla, Bora Bora.
        if ((0 until n).all { words[at + n + it].first().isUpperCase() && !plain[at + it].matches(first) }) return false
        if (n == 1) return plain[at] !in meant
        return (0 until n).any { plain[at + it] !in meant } && (0 until n).map { plain[at + it] }.toSet().size > 1
    }
}
