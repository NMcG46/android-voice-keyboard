// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.memory

import android.content.Context
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.gesture.SwipeDecoder
import helium314.keyboard.latin.personalization.PersonalizationHelper
import helium314.keyboard.latin.suggestions.CleanWords
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.getSecondaryLocales
import helium314.keyboard.latin.utils.locale
import helium314.keyboard.latin.utils.prefs
import java.util.Locale
import kotlin.math.log2

/** What is worth learning from old chats: words and phrases, with how strongly to learn them. */
class ChatLesson(val words: Map<String, Int>, val phrases: Map<List<String>, Int>) {
    companion object {
        private const val MOST_WORDS = 3_000
        private const val MOST_PHRASES = 6_000
        /** A word no dictionary knows is a typo until it was used this often. */
        private const val NEW_WORD_USES = 3
        private const val PHRASE_USES = 3

        /**
         * [knows] says whether the dictionary has a word in exactly this spelling. [learnedElsewhere] are words another
         * keyboard learned, which come without counts.
         */
        fun plan(counts: WordCounts?, learnedElsewhere: Set<String>, knows: (String) -> Boolean): ChatLesson {
            val spelling = HashMap<String, String?>() // by lowercase word, null for one that must not be learned
            val uses = HashMap<String, Int>()
            val written = counts?.words.orEmpty()
            for ((lower, forms) in written.entries.groupBy { it.key.lowercase() }) {
                val used = forms.sumOf { it.value }
                uses[lower] = used
                // capitals at the start of a sentence are automatic
                val inside = forms.map { it.key to it.value - (counts?.firsts?.get(it.key) ?: 0) }.filter { it.second > 0 }
                val usual = inside.maxByOrNull { it.second }?.first ?: lower
                spelling[lower] = spell(lower, usual, knows)?.takeIf { if (knows(it)) used > 1 else used >= NEW_WORD_USES && !isSlip(lower, knows) }
            }
            for (word in learnedElsewhere) {
                val lower = word.lowercase()
                if (lower in spelling || knows(lower) || knows(word)) continue // already known, so nothing to learn from it
                val spelled = spell(lower, word, knows) ?: continue
                // other keyboards learn typos too, and here is no count to tell them apart
                if (isSlip(lower, knows) || spelled == lower && isNearKnown(lower, knows)) continue
                spelling[lower] = spelled
                uses[lower] = 1
            }
            val words = uses.entries.filter { spelling[it.key] != null }.sortedByDescending { it.value }
                // everyone uses "the" a lot, so new words get in first
                .let { all -> all.filterNot { knows(spelling[it.key]!!) } + all.filter { knows(spelling[it.key]!!) } }
                .take(MOST_WORDS).associate { spelling[it.key]!! to strength(it.value) }
            val phrases = HashMap<List<String>, Int>()
            for ((phrase, used) in counts?.phrases.orEmpty()) {
                val spelled = phrase.split(' ').map { if (it.isEmpty()) "" else spelling[it.lowercase()] ?: "?" }
                if ("?" in spelled || spelled.last() !in words || spelled.zipWithNext().any { (a, b) -> CleanWords.isBadAfter(a, b) }) continue
                phrases.merge(spelled, used, Int::plus)
            }
            return ChatLesson(words, phrases.entries.filter { it.value >= PHRASE_USES }.sortedByDescending { it.value }.take(MOST_PHRASES)
                .associate { it.key to strength(it.value) })
        }

        private fun spell(lower: String, usual: String, knows: (String) -> Boolean): String? {
            if (lower.length < 2 && lower !in setOf("i", "a") || CleanWords.isBad(lower)) return null
            val capital = lower.replaceFirstChar { it.uppercase() }
            return when {
                knows(lower) -> lower
                knows(capital) -> capital
                knows(usual) -> usual
                usual.length > 4 && usual.none { it.isLowerCase() } -> lower // someone shouting
                else -> usual
            }
        }

        /** "soooo", "dont" */
        private fun isSlip(lower: String, knows: (String) -> Boolean): Boolean {
            if ((2 until lower.length).any { lower[it] == lower[it - 1] && lower[it] == lower[it - 2] }) return true
            if ('\'' in lower) return false
            return (1 until lower.length).any { i ->
                val with = lower.substring(0, i) + "'" + lower.substring(i)
                knows(with) || knows(with.replaceFirstChar { it.uppercase() })
            }
        }

        /** One letter too many, too few, swapped or wrong. */
        private fun isNearKnown(word: String, knows: (String) -> Boolean): Boolean {
            if (word.length < 4) return false
            for (i in word.indices) {
                if (knows(word.removeRange(i, i + 1))) return true
                if (i > 0 && knows(word.substring(0, i - 1) + word[i] + word[i - 1] + word.substring(i + 1))) return true
                for (c in 'a'..'z') {
                    if (knows(word.replaceRange(i, i + 1, c.toString())) || knows(word.substring(0, i) + c + word.substring(i))) return true
                }
            }
            return false
        }

        /** Twice as often counts for one more, or a year of chats would drown out what is typed today. */
        private fun strength(used: Int) = (2 + log2(used.toFloat()).toInt()).coerceAtMost(9)

        /** The languages the keyboard types in, the main one first. */
        fun languages(context: Context): List<Locale> {
            val main = SubtypeSettings.getSelectedSubtype(context.prefs())
            return listOf(main.locale()) + getSecondaryLocales(main.extraValue)
        }

        /**
         * Teaches the keyboard and returns how many words it learned. Not for the main thread, takes some seconds.
         * Works the same whether or not the keyboard is in use.
         */
        fun teach(context: Context, counts: WordCounts?, learnedElsewhere: Set<String>): Int {
            val locales = languages(context)
            val dictionaries = locales.associateWith { DictionaryFactory.createMainDictionaryCollection(context, it, false) }
            try {
                val known = HashMap<String, Boolean>()
                val lesson = plan(counts, learnedElsewhere) { word -> known.getOrPut(word) { dictionaries.values.any { it.isValidWord(word) } } }
                // with two languages each word goes to the one that knows it
                fun home(word: String) = locales.firstOrNull { dictionaries.getValue(it).isValidWord(word) } ?: locales.first()
                val now = (System.currentTimeMillis() / 1000).toInt()
                val histories = locales.associateWith { PersonalizationHelper.getUserHistoryDictionary(context, it) }
                var waiting = 0
                fun learn(before: NgramContext, word: String, times: Int) {
                    val history = histories.getValue(home(word))
                    repeat(times) { history.updateEntriesForWord(before, word, true, 1, now) }
                    waiting += times
                    if (waiting < 200) return
                    waiting = 0
                    histories.values.forEach { it.awaitChanges() } // typing needs the same queue, so never fill it up
                }
                for ((word, times) in lesson.words) learn(NgramContext.EMPTY_PREV_WORDS_INFO, word, times)
                for ((phrase, times) in lesson.phrases) {
                    val before = phrase.dropLast(1).fold(NgramContext.EMPTY_PREV_WORDS_INFO) { all, word ->
                        if (word.isEmpty()) NgramContext.BEGINNING_OF_SENTENCE else all.getNextNgramContext(NgramContext.WordInfo(word))
                    }
                    learn(before, phrase.last(), times)
                }
                for (history in histories.values) {
                    history.onFinishInput() // writes it to the phone
                    history.awaitChanges()
                }
                SwipeDecoder.personalWordsChanged()
                return lesson.words.size
            } finally {
                dictionaries.values.forEach(Dictionary::close)
            }
        }
    }
}
