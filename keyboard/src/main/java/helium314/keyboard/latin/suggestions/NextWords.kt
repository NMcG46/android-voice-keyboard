// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.content.Context
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.utils.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * What people usually write next: at the start of a message, and after two words. The main dictionary only knows
 * what follows a single word. Made from everyday conversations by tools/words, the file format is described there.
 */
class NextWords(bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val words: List<String>
    private val ids: Map<String, Int>
    private val count: Int
    private val keysAt: Int
    private val nextAt: Int
    private val scoresAt: Int
    private val starts: List<Pair<String, Int>>

    init {
        require(bytes.size > HEADER && String(bytes, 0, 4, Charsets.US_ASCII) == MAGIC) { "not a next word file" }
        val textSize = data.getInt(8)
        count = data.getInt(12)
        words = String(bytes, HEADER, textSize, Charsets.UTF_8).split('\n')
        ids = HashMap<String, Int>(words.size * 2).also { words.forEachIndexed { i, word -> it[word.lowercase(Locale.ENGLISH)] = i } }
        keysAt = align(HEADER + textSize)
        nextAt = keysAt + 4 * count
        scoresAt = nextAt + 2 * EACH * count
        val startsAt = align(scoresAt + EACH * count)
        starts = List(data.getInt(16)) { words[short(startsAt + 4 * it)] to short(startsAt + 4 * it + 2) }
    }

    /** Words with a score on the scale of the main dictionary, best first. Empty if there is nothing to say. */
    fun after(context: NgramContext): List<Pair<String, Int>> {
        if (context.isNthPrevWordBeginningOfSentence(1)) return starts
        if (context.prevWordCount < 2) return emptyList()
        val last = id(context, 1) ?: return emptyList()
        val before = id(context, 2) ?: return emptyList()
        val at = find(before.toLong() shl 16 or last.toLong())
        if (at < 0) return emptyList()
        return (0 until EACH).mapNotNull { i ->
            val word = short(nextAt + 2 * (i * count + at))
            if (word == START) null else words[word] to (data.get(scoresAt + i * count + at).toInt() and 0xFF)
        }
    }

    private fun id(context: NgramContext, n: Int): Int? =
        if (context.isNthPrevWordBeginningOfSentence(n)) START
        else context.getNthPrevWord(n)?.let { ids[it.toString().replace('\u2019', '\'').lowercase(Locale.ENGLISH)] }

    private fun find(key: Long): Int {
        var low = 0
        var high = count - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val found = data.getInt(keysAt + 4 * mid).toLong() and 0xFFFFFFFFL
            if (found == key) return mid
            if (found < key) low = mid + 1 else high = mid - 1
        }
        return -1
    }

    private fun short(at: Int) = data.getShort(at).toInt() and 0xFFFF

    companion object {
        private const val TAG = "NextWords"
        private const val MAGIC = "NXW1"
        private const val HEADER = 20
        private const val EACH = 4
        private const val START = 0 // no word: the start of a sentence

        private fun align(at: Int) = (at + 3) / 4 * 4

        @Volatile
        private var english: NextWords? = null

        /** Null for other languages, and until [load] is done. */
        fun of(locale: Locale): NextWords? = if (locale.language == "en") english else null

        /** Reads the file once, not on the main thread. */
        @Synchronized
        fun load(context: Context, locale: Locale) {
            if (locale.language != "en" || english != null) return
            try {
                english = NextWords(context.assets.open("words/next_en.bin").use { it.readBytes() })
            } catch (e: Exception) {
                Log.e(TAG, "no next words", e) // the main dictionary still has some
            }
        }
    }
}
