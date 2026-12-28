package com.voicerewriter.textproc

/**
 * Speech services end nearly everything with a period. This gives a short sentence that can only be praise, thanks or
 * delight its exclamation point: "Wow, nice job!". It only ever changes the mark, and in any doubt the period stays.
 * English only.
 */
object Excitement {
    private const val MOST_WORDS = 12
    private const val MOST_LETTERS = 100

    private const val SUPER = "awesome|amazing|fantastic|incredible|wonderful|brilliant|excellent|phenomenal|outstanding"
    private const val GOOD = "$SUPER|great|perfect|beautiful|hilarious|so (?:cool|good|nice|sweet|exciting|funny|fun)|(?:really|super) (?:cool|exciting)|exciting"
    private const val VERY = "(?:(?:just|so|really|absolutely|truly|freaking|pretty) )?"
    private const val FOR = "(?: (?:for|of|to|with|on|from) [\\w' ]+)?"
    private val delight = listOf(
        "wow|whoa|yay|woohoo|woo hoo|hooray|hurray|omg|$SUPER",
        "(?:that's|that is|this is|you're|you are|you guys are|you look|that looks|this looks|that sounds|sounds) $VERY(?:$GOOD)(?: (?:news|work|job|idea|to hear))?",
        "you (?:did|crushed|nailed|killed) (?:it|(?:such )?an? (?:$SUPER|great|good) job|$SUPER|great)$FOR",
        "$VERY(?:nice|great|good|$SUPER) (?:job|work|going|catch|shot|news)$FOR",
        "(?:great|$SUPER) idea",
        "well done|way to go|keep it up|good luck$FOR|best of luck$FOR",
        "(?:congrats|congratulations)$FOR",
        "(?:happy (?:birthday|anniversary|new year|holidays|thanksgiving|easter|halloween|mother's day|father's day|valentine's day)|merry christmas)(?: [\\w']+){0,3}",
        "(?:i )?(?:really |just |absolutely )?(?:love|loved) (?:it|this|that)(?: so much)?",
        "(?:(?:i|we) )?(?:just )?can't wait(?: to (?:see|meet|hear|try|get|go|come|be|start|hang|catch|have|do|watch|visit)(?: [\\w']+){0,6})?",
        "(?:i'm|i am|we're|we are) (?:so|super|really) (?:excited|proud|thrilled|pumped|happy for)(?: [\\w']+){0,7}",
        "(?:thank you|thanks) so much$FOR",
        "what an? (?:$SUPER|great|beautiful|perfect) [\\w']+(?: [\\w']+)?",
        "how (?:cool|awesome|exciting|fun|sweet|amazing|wonderful)(?: (?:is that|was that))?",
    ).joinToString("|").let { rx("^(?:$it)$") }

    /** May come before or after the delight without a comma, or stand next to it as a part of its own. */
    private const val SMALL = "oh|oh my god|oh my gosh|man|dude|bro|hey|hi|ok|okay|yes|yeah|well|and|so|honestly|guys|everyone|everybody|buddy|team|y'all|thanks|thank you|today|again"
    private val before = rx("^(?:(?:$SMALL|wow|whoa|omg|yay) )+")
    private val after = rx("(?: (?:$SMALL))+$")
    private val small = rx("^(?:$SMALL)(?: (?:$SMALL))*$")
    /** "Wow, look at that." After a wow nearly everything is excited, unless it's bad news. */
    private val afterWow = rx("^(?:that's|that is|that was|this is|it's|you|look|what|i love|i can't believe)\\b.*")
    private val sour = rx("\\b(?:bad|sad|terrible|awful|horrible|sucks?|expensive|hard|rough|tough|too|wrong|late|died|sick|hurts?|crap|damn)\\b")
    /** Turns any of these around: "That's awesome but I can't make it". */
    private val however = rx("\\b(?:but|though|except|if|not|no|never|nothing|sorry|unfortunately|(?!can't (?:wait|believe))\\w+n't)\\b")
    private val wowed = rx("^(?:(?:$SMALL) )*(?:wow|whoa|omg)\\b")
    private val name = rx("^\\p{Lu}[\\p{L}'’-]*(?: \\p{Lu}[\\p{L}'’-]*)?$")

    fun add(text: String): String {
        val out = StringBuilder(text.length + 4)
        var from = 0
        for (i in 0..text.length) {
            val c = text.getOrNull(i)
            if (c != null && c != '\n' && c != '!' && c != '?' && c != '.') continue
            // The dots in "3.5", "example.com" and "..." don't end anything.
            if (c == '.' && text.getOrNull(i + 1).let { it != null && !it.isWhitespace() }) continue
            val said = text.substring(from, i)
            // One word without a mark may be going into a sentence that is already in the box, or into a search.
            val ends = c == '.' || (c == null || c == '\n') && said.trim().contains(' ')
            out.append(said)
            if (ends && said.length <= MOST_LETTERS && isExcited(said)) out.append('!') else if (c == '.') out.append(c)
            if (c != null && c != '.') out.append(c)
            from = i + 1
        }
        return out.toString()
    }

    private fun isExcited(said: String): Boolean {
        val parts = said.trim().replace('’', '\'').split(rx("\\s*,\\s*"))
        if (parts.sumOf { it.split(' ').size } > MOST_WORDS || however.containsMatchIn(said.lowercase().replace('’', '\''))) return false
        var delighted = false
        var wow = false
        for ((i, part) in parts.withIndex()) {
            val plain = part.lowercase()
            val core = before.replace(plain, "").let { after.replace(it, "") }
            wow = wow || wowed.containsMatchIn(plain)
            when {
                delight.matches(plain) || delight.matches(core) -> delighted = true
                wow && core.isEmpty() -> delighted = true
                wow && afterWow.matches(core) && !sour.containsMatchIn(core) -> delighted = true
                small.matches(plain) -> {}
                // "Nice job, Mark" and "Mark, nice job".
                name.matches(part) && (i > 0 || parts.size > 1) -> {}
                // "Nice job Mark", which arrives without its comma.
                nameless(part)?.let { delight.matches(it) } == true -> delighted = true
                else -> return false
            }
        }
        return delighted
    }

    private fun nameless(part: String): String? {
        val at = part.lastIndexOf(' ')
        return if (at > 0 && part[at + 1].isUpperCase()) before.replace(part.substring(0, at).lowercase(), "") else null
    }
}
