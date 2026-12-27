// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.dictionary.Dictionary

/**
 * Keeps good suggestions in sight while a word is typed. On its own the engine mostly forgets with the first letter what
 * it expected after the words before, and one wrong letter replaces the right word by rare ones that match better.
 */
class KeepShown {
    private class Shown(val typed: String, val context: NgramContext, val words: List<SuggestedWordInfo>)

    // lookups come from different threads, so only replaced as a whole
    @Volatile private var last: Shown? = null

    /**
     * Changes the order of [candidates], which has no typed word. The first [fixed] ones stay where they are.
     * @param expected the next words expected before anything was typed, best first
     * @param talked words of the conversation that go on from what is typed, best first
     */
    fun apply(typed: String, typedIsWord: Boolean, context: NgramContext, expected: List<SuggestedWordInfo>, talked: List<SuggestedWordInfo>,
              candidates: MutableList<SuggestedWordInfo>, fixed: Int) {
        val before = last?.takeIf { it.context == context && it.typed.length < typed.length && typed.startsWith(it.typed, true) }

        val fitting = expected.filter { it.mWord.length > typed.length && it.mWord.startsWith(typed, true) }
        for ((i, info) in fitting.take(if (typed.length == 1) EXPECTED_FIRST_LETTER else 1).withIndex())
            moveUp(info, fixed + i, candidates)

        // one of the words being talked about, unless there is one already
        val shown = candidates.take(VISIBLE)
        if (talked.isNotEmpty() && talked.none { word -> shown.any { it.mWord.equals(word.mWord, true) } })
            moveUp(talked.first(), if (typed.length < TALK_LETTERS) VISIBLE - 1 else maxOf(fixed, 1), candidates)

        // what is a word already is hardly a slip
        if (!typedIsWord && typed.length > 1) {
            val rank = expected.withIndex().associate { (i, info) -> info.mWord to i }
            // how likely it is meant: how common it is, and more if it is expected here
            fun weight(info: SuggestedWordInfo) = commonness(info) + (BONUS - (rank[info.mWord] ?: BONUS) * STEP).coerceAtLeast(0)
            val kept = (before?.words.orEmpty() + expected.take(EXPECTED_WITH_SLIP)).distinctBy { it.mWord }
                .filter { info -> candidates.take(VISIBLE).none { it.mWord == info.mWord } && fitsWithOneSlip(typed, info.mWord) }
                .sortedWith(compareByDescending<SuggestedWordInfo> { it.mWord.startsWith(typed, true) }.thenByDescending(::weight))
            for (info in kept.take(VISIBLE - 1)) {
                val visible = candidates.take(VISIBLE)
                if (visible.size < VISIBLE) {
                    candidates.add(info)
                    continue
                }
                val completes = info.mWord.startsWith(typed, true)
                val weakest = visible.indices
                    // a common word that goes on like this is better than one that only fits with a slip
                    .filter { it >= fixed && talked.none { word -> word.mWord == visible[it].mWord } && (completes || !visible[it].mWord.startsWith(typed, true) || weight(visible[it]) < COMMON) }
                    .minByOrNull { if (visible[it].mWord.equals(typed, true)) 0 else weight(visible[it]) } ?: break
                if (!visible[weakest].mWord.equals(typed, true) && weight(visible[weakest]) >= weight(info)) continue
                candidates.removeAll { it.mWord == info.mWord }
                val replaced = candidates.removeAt(weakest)
                candidates.add(VISIBLE - 1, info)
                candidates.add(VISIBLE, replaced)
            }
        }
        last = Shown(typed, context, candidates.take(VISIBLE))
    }

    /** When the keyboard closes: some of the words may come from a chat. */
    fun forget() { last = null }

    private fun moveUp(info: SuggestedWordInfo, to: Int, candidates: MutableList<SuggestedWordInfo>) {
        val at = candidates.indexOfFirst { it.mWord == info.mWord }
        if (at in 0..to) return
        val own = if (at >= 0) candidates.removeAt(at) else info
        candidates.add(minOf(to, candidates.size), own)
    }

    companion object {
        /** Words the strip shows at once */
        const val VISIBLE = 3
        private const val EXPECTED_FIRST_LETTER = 2
        /** From this many letters on, a word of the conversation comes second instead of third. */
        private const val TALK_LETTERS = 2

        // found with SuggestQualityTest
        private const val COMMON = 120
        private const val EXPECTED_WITH_SLIP = 6
        private const val BONUS = 60
        private const val STEP = 6

        private const val TALKED = 180

        /** 0 to 255 for words from the dictionary, more for the user's own */
        private fun commonness(info: SuggestedWordInfo): Int =
            when (info.mSourceDict.mDictType) {
                Dictionary.TYPE_MAIN -> info.mSourceDict.getFrequency(info.mWord)
                Talk.TYPE -> TALKED
                else -> 256
            }

        /** Whether [typed] is the beginning of [word] with at most one letter wrong, missing, too much or swapped. */
        fun fitsWithOneSlip(typed: String, word: String): Boolean {
            val a = typed.lowercase()
            val b = word.lowercase()
            var i = 0
            while (i < a.length && i < b.length && a[i] == b[i]) i++
            if (i == a.length) return true
            fun rest(fromA: Int, fromB: Int) = fromA >= a.length || fromB <= b.length && b.startsWith(a.substring(fromA), fromB)
            return rest(i + 1, i + 1) || rest(i, i + 1) || rest(i + 1, i)
                || i + 1 < a.length && i + 1 < b.length && a[i] == b[i + 1] && a[i + 1] == b[i] && rest(i + 2, i + 2)
        }
    }
}
