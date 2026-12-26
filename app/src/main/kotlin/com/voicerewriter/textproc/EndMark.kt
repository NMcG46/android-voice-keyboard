package com.voicerewriter.textproc

/** Puts in the marks that the speech model on the phone leaves out: between sentences, at the end, and in "Mr.". English only. */
object EndMark {
    private const val FEWEST_WORDS = 3
    private val asking = setOf("who", "whose", "what", "what's", "when", "when's", "where", "where's", "which", "why", "how", "how's", "who's",
        "can", "could", "would", "will", "should", "shall", "is", "are", "am", "was", "were", "do", "does", "did",
        "have", "has", "isn't", "aren't", "wasn't", "don't", "doesn't", "didn't", "can't", "couldn't", "won't", "wouldn't", "shouldn't")
    private val people = setOf("i", "you", "he", "she", "it", "we", "they", "the", "a", "an", "this", "that", "these", "those", "there",
        "my", "your", "his", "her", "our", "their", "anyone", "anybody", "everyone", "someone")
    /** "Will do that" and "would love to" leave out the "I", and are not questions. */
    private val telling = setOf("do", "get", "be", "try", "take", "send", "call", "not", "also", "definitely", "see", "have", "make", "just", "love",
        "confirm", "say", "probably", "like", "been", "going", "let", "check", "fine", "good", "bring", "come", "go", "help")
    private val openers = setOf("so", "and", "but", "hey", "hi", "ok", "okay", "well", "oh", "also")
    /** After these, "what a day" and "when I get home, I'll call" are not questions. */
    private val exclaims = rx("^(what an?|how (nice|cool|great|funny|sweet|awesome)) ", RegexOption.IGNORE_CASE)
    private val tag = rx(", (right|okay|ok|yeah|(isn't|aren't|wasn't|don't|doesn't|didn't|won't|can't) (it|you|he|she|we|they))$", RegexOption.IGNORE_CASE)

    /** These only have a capital at the start of a sentence, so the one before them has ended. */
    private val begins = rx("(?<=[\\s(\"]|^)([a-z][a-z']*) (He|She|It|We|They|You|The|This|That|These|Those|There|And|But|So|If|When|Then|My|Your|His|Her|Our|Their|It's|He's|She's|We're|They're|That's|There's|Can|Could|Would|Do|Did|Please|Let's|What|Where|Why|How) (?=[a-z])")
    private val titles = listOf(rx("\\b[Mm]ister (?=[A-Z])") to "Mr. ", rx("\\b[Mm]issus (?=[A-Z])") to "Mrs. ")

    fun add(text: String): String {
        val parted = begins.replace(text) { "${it.groupValues[1]}. ${it.groupValues[2]} " }
        return last(titles.fold(parted) { t, (from, to) -> from.replace(t, to) })
    }

    private fun last(text: String): String {
        val end = text.trimEnd()
        val last = end.lastOrNull() ?: return text
        if (!last.isLetterOrDigit() && last != '%' && last != ')') return text
        val line = end.substringAfterLast('\n')
        // Items of a list, addresses and codes are left alone.
        if (rx("^(\\d+\\.|-|•) ").containsMatchIn(line)) return text
        val sentence = line.split(rx("(?<=[.!?])\\s+")).last()
        val words = sentence.split(rx("\\s+"))
        if (words.size < FEWEST_WORDS || words.last().any { it == '/' || it == '@' } || rx("\\w\\.\\w").containsMatchIn(words.last())) return text
        return end + if (isQuestion(sentence, words)) "?" else "."
    }

    private fun isQuestion(sentence: String, words: List<String>): Boolean {
        if (tag.containsMatchIn(sentence)) return true
        val plain = words.map { it.lowercase().replace('’', '\'').trim(',') }.dropWhile { it in openers }
        val first = plain.firstOrNull() ?: return false
        if (first !in asking || exclaims.containsMatchIn(plain.joinToString(" "))) return false
        val second = plain.getOrNull(1).orEmpty()
        return when (first) {
            // "When I get home, call me" tells. "When are you home" asks.
            "when", "where", "what", "how", "why", "which", "who" -> second in asking && first != "which" || first == "why" && second == "not" ||
                first == "how" && second in setOf("much", "many", "long", "far", "about", "come", "often", "soon") || first == "what" && second in setOf("time", "about", "kind", "day", "if") ||
                first == "who" && second !in people || first == "which" && second !in asking
            "whose", "what's", "when's", "where's", "how's", "who's" -> true
            // "Have a good day" and "do the dishes" tell. "Do you" asks.
            "do", "have" -> second in setOf("i", "you", "we", "they", "any", "anyone", "anybody", "these", "those")
            "don't" -> second in setOf("you", "we", "they", "i")
            "will", "can", "could", "would", "should", "shall", "is", "are", "am", "was", "were", "does", "did", "has" -> second !in telling
            else -> second in people
        }
    }
}
