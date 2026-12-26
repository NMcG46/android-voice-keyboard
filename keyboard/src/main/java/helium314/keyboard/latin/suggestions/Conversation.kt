// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.utils.SuggestionResults
import java.util.Locale
import kotlin.math.abs

/**
 * The words of the conversation on screen, so suggestions and corrections fit what is being talked about.
 * Lives in memory only: never saved, learned from, logged or sent, and forgotten when the keyboard closes.
 */
object Conversation {
    /** Reads the text on screen of an app away from the main thread, oldest first. The app provides it, and calls [failed] if it can't. */
    @Volatile
    var reader: ((appPackage: String, done: (String) -> Unit) -> Unit)? = null

    @Volatile
    var talk: Talk = Talk.NONE
        private set

    /** Why the screen could not be read the last time, null if it could */
    @Volatile
    private var problem: String? = "not tried yet"
    @Volatile
    private var found = 0
    private var helped = 0

    /** The app could not read the screen. [why] is shown in "Copy report", so it says nothing about what is on it. */
    fun failed(why: String) { problem = why }

    /** For "Copy report": whether it works and how many words there were, never which. */
    fun summary(): String = problem ?: "read, $found different words found the last time, $helped of them offered while typing"

    internal fun offered() { helped++ }

    private val main = Handler(Looper.getMainLooper())
    private var app = ""
    private var text = ""
    private var lookedAt = 0L
    private var visit = 0

    /** Looks at the screen again, unless that was only just done. Main thread. */
    fun follow(appPackage: String, changed: () -> Unit) {
        val read = reader ?: return
        val now = SystemClock.uptimeMillis()
        if (appPackage != app) forget()
        else if (now - lookedAt < LOOK_AGAIN_MS) return
        app = appPackage
        lookedAt = now
        val asked = visit
        read(appPackage) { seen ->
            // still away from the main thread
            val short = seen.takeLast(MAX_CHARS)
            val said = Talk.of(short)
            problem = null
            found = said.size
            main.post {
                if (asked != visit || short == text) return@post
                text = short
                talk = said
                changed()
            }
        }
    }

    fun forget() {
        visit++
        app = ""
        text = ""
        lookedAt = 0L
        talk = Talk.NONE
    }

    private const val LOOK_AGAIN_MS = 3000L
    private const val MAX_CHARS = 4000
}

/** What was said, ready to look up while typing. Never changes, so any thread can use it. */
class Talk private constructor(private val words: Map<String, Said>, private val next: Map<String, List<Next>>) {
    /** [sure]: seen often enough, or written like a name, to trust the spelling although no dictionary has it */
    private class Said(val form: String, val recency: Float, val sure: Boolean, val count: Int)

    /** [again]: said after the same word more than once. A single time says nothing, it can even be a button's label. */
    private class Next(val form: String, val again: Boolean)

    val isEmpty get() = words.isEmpty()
    val size get() = words.size

    /** The words of the conversation [typed] could become, the likeliest first. [isWord] asks the dictionaries. */
    fun goingOn(typed: String, isWord: (String) -> Boolean): List<String> {
        if (isEmpty || typed.isEmpty() || !typed.all { it.isLetter() || it == '\'' }) return emptyList()
        val lower = typed.lowercase()
        return words.entries
            .filter { (key, said) -> key.length > lower.length && key.startsWith(lower) && isTelling(key) && key !in BUTTONS && (said.sure || isWord(key)) }
            .sortedByDescending { (_, said) -> said.count.coerceAtMost(3) + 2 * said.recency }
            .take(3).map { it.value.form }
    }

    /** As suggestions, best first */
    fun infos(words: List<String>, locale: Locale) = SuggestionResults(words.size.coerceAtLeast(1), false, false).apply {
        words.forEachIndexed { i, word -> add(info(word, WEAK_SCORE - i, SuggestedWordInfo.KIND_COMPLETION, locale)) }
    }

    /** Moves words from the conversation up, and adds the ones no dictionary has. [isWord] asks the dictionaries. */
    fun adjust(results: SuggestionResults, typed: String, wordBefore: String?, locale: Locale, isWord: (String) -> Boolean) {
        if (isEmpty) return
        if (typed.isEmpty()) return adjustNext(results, wordBefore, locale)
        lift(results) { word -> words[word.lowercase()]?.takeIf { isTelling(word) }?.let { (BOOST * (0.5f + it.recency / 2)).toInt() } ?: 0 }
        addNames(results, typed, locale, isWord)
    }

    /** For swipes: only moves words the swipe already matched. */
    fun adjustSwipe(results: SuggestionResults) {
        if (!isEmpty) lift(results) { word -> words[word.lowercase()]?.takeIf { isTelling(word) }?.let { (BOOST * (0.5f + it.recency / 2)).toInt() } ?: 0 }
    }

    private fun adjustNext(results: SuggestionResults, wordBefore: String?, locale: Locale) {
        val said = next[wordBefore?.lowercase() ?: return] ?: return
        lift(results) { word -> if (said.any { it.form.equals(word, true) }) NEXT_BOOST else 0 }
        val missing = said.filter { it.again }.map { it.form }.filter { word -> results.none { it.mWord.equals(word, true) } }.take(2)
        // behind the best guess, which knows the language better than a handful of messages
        val score = (results.firstOrNull()?.mScore ?: NEXT_SCORE) - 1
        missing.forEachIndexed { i, word -> results.add(info(word, score - i, SuggestedWordInfo.KIND_PREDICTION, locale)) }
    }

    private fun addNames(results: SuggestionResults, typed: String, locale: Locale, isWord: (String) -> Boolean) {
        if (typed.length < 2 || !typed.all { it.isLetter() || it == '\'' }) return
        val lower = typed.lowercase()
        val typedIsWord by lazy { isWord(typed) || isWord(lower) }
        val best = results.firstOrNull()?.mScore ?: 0
        val behindBest = (best - 1).coerceAtLeast(WEAK_SCORE)
        var added = 0
        for ((key, said) in words) { // latest first
            if (added == 2) break
            if (!said.sure && key != lower || key.length < 3) continue
            val same = key == lower
            val slip = !same && isSlip(lower, key)
            if (!same && !slip && !(key.length > lower.length && key.startsWith(lower))) continue
            if (isWord(said.form) || isWord(key) || results.any { it.mWord.equals(said.form, true) }) continue
            val score = when {
                // written by someone in this conversation, so it stays as it is instead of being corrected
                same || slip && !typedIsWord -> maxOf(best.coerceAtMost(Int.MAX_VALUE - 1) + 1, SURE_SCORE)
                else -> behindBest
            }
            val kind = if (same || slip) SuggestedWordInfo.KIND_CORRECTION else SuggestedWordInfo.KIND_COMPLETION
            results.add(info(if (same && !said.sure) typed else said.form, score, kind, locale))
            added++
        }
    }

    private fun lift(results: SuggestionResults, by: (String) -> Int) {
        val lifted = results.mapNotNull { info ->
            // shortcuts and fixed corrections have the highest score there is
            by(info.mWord).takeIf { it > 0 && info.mScore < Int.MAX_VALUE - it }?.let { info to it }
        }
        lifted.forEach { results.remove(it.first) }
        lifted.forEach { (info, boost) ->
            results.add(SuggestedWordInfo(info.mWord, info.mPrevWordsContext, info.mScore + boost, info.mKindAndFlags,
                info.mSourceDict, info.mIndexOfTouchPointOfSecondWord, info.mAutoCommitFirstWordConfidence))
        }
    }

    private fun info(word: String, score: Int, kind: Int, locale: Locale) = SuggestedWordInfo(word, "", score, kind,
        object : Dictionary.PhonyDictionary(TYPE, locale) {}, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    companion object {
        val NONE = Talk(emptyMap(), emptyMap())
        const val TYPE = "conversation"

        // Dictionary scores of a typed word are around 1 to 2 million: this decides close calls, no more.
        private const val BOOST = 80_000
        private const val SURE_SCORE = 1_600_000
        private const val WEAK_SCORE = 100_000
        // Guesses for the next word score up to about 250.
        private const val NEXT_BOOST = 40
        private const val NEXT_SCORE = 100
        private const val MAX_WORDS = 600

        private val word = Regex("\\p{L}[\\p{L}\\p{M}]*(?:['’-]\\p{L}[\\p{L}\\p{M}]*)*")
        private val notWords = Regex("\\S*(?:://|@|\\d)\\S*|www\\.\\S+")

        /** Said in nearly every chat, so they tell nothing about this one. */
        private val everyday = ("that this with have your from they will just what when were been would could should there their then than them " +
            "some about like know want need going good yeah okay here more also into over only very much well make").split(' ').toSet()

        /** On the screen of nearly every chat app, without anyone saying it */
        private val BUTTONS = ("comment comments share shares reply replies like likes follow following message messages send sent seen delivered " +
            "active photo photos camera voice video call search write type today yesterday online minutes hours option options button menu " +
            "back profile picture settings notification notifications emoji sticker attachment attach press double open close").split(' ').toSet()

        private fun isTelling(word: String) = word.length > 3 && word.lowercase() !in everyday

        fun of(text: String): Talk {
            class Seen(var form: String, var count: Int = 0, var at: Int = 0, var name: Boolean = false)
            val seen = LinkedHashMap<String, Seen>()
            val pairs = HashMap<String, LinkedHashMap<String, MutableList<Int>>>()
            var at = 0
            for (line in text.lineSequence()) {
                val clean = notWords.replace(line, "|")
                val found = word.findAll(clean).toList()
                val shouted = found.size > 1 && found.all { w -> w.value.length > 1 && w.value.all { !it.isLetter() || it.isUpperCase() } }
                // a contact's name above the chat or a message
                val title = found.size in 1..3 && found.all { it.value.first().isUpperCase() }
                found.forEachIndexed { i, match ->
                    val form = match.value.replace('’', '\'').let { if (shouted) it.lowercase() else it }
                    val key = form.lowercase()
                    val gap = if (i == 0) null else clean.substring(found[i - 1].range.last + 1, match.range.first)
                    val midSentence = gap != null && gap.none { it in ".!?:|\n" }
                    val name = !shouted && form.first().isUpperCase() && form.drop(1).any { it.isLowerCase() } && (midSentence || title)
                    val entry = seen.getOrPut(key) { Seen(form) }
                    entry.count++
                    entry.at = ++at
                    if (name && !entry.name) { entry.name = true; entry.form = form }
                    else if (!entry.name && form.first().isLowerCase()) entry.form = form
                    if (gap != null && gap.isBlank()) {
                        val after = pairs.getOrPut(found[i - 1].value.replace('’', '\'').lowercase()) { LinkedHashMap() }
                        after.getOrPut(key) { ArrayList(1) } += at
                    }
                }
            }
            if (at == 0) return NONE
            val words = seen.entries.sortedByDescending { it.value.at }.take(MAX_WORDS)
                .associate { (key, w) -> key to Said(w.form, w.at.toFloat() / at, w.name || w.count > 1, w.count) }
            val next = pairs.mapValues { (_, after) ->
                after.entries.sortedByDescending { it.value.sum() }.mapNotNull { (key, places) -> words[key]?.let { Next(it.form, places.size > 1) } }.take(3)
            }
            return Talk(words, next)
        }

        /** One wrong, missing, extra or swapped letter in a word long enough for that to be clear. */
        internal fun isSlip(typed: String, word: String): Boolean {
            if (typed.length < 4 || word.length < 4 || abs(typed.length - word.length) > 1 || typed[0] != word[0]) return false
            val start = typed.commonPrefixWith(word).length
            val a = typed.substring(start)
            val b = word.substring(start)
            return when {
                a.length == b.length -> a.drop(1) == b.drop(1)
                    || a.length > 1 && a[0] == b[1] && a[1] == b[0] && a.drop(2) == b.drop(2)
                a.length < b.length -> a == b.drop(1) && a.isNotEmpty() // still typing if only the last letter is missing
                else -> a.drop(1) == b
            }
        }
    }
}
