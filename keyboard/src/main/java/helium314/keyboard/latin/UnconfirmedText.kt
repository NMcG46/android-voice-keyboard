// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

/**
 * The text before the cursor after each edit the app has not confirmed yet.
 *
 * An app may restart its text box while the user types. Until the keyboard hears about it, everything it sends goes to
 * the closed connection and is dropped without a word. After the restart the box then still has the text of an earlier
 * edit, and [missing] tells what to send again. Kept in memory only, and only until the app confirms.
 */
class UnconfirmedText {
    /** Delete [delete] chars before the cursor, then insert [insert]. */
    class Missing(val delete: Int, val insert: String)

    private class State(val before: String, val cursor: Int)

    /** The first one is the last state known to have arrived, or the one before the first edit. */
    private val states = ArrayDeque<State>()
    private var lastEditTime = 0L
    private var resent = 0

    val isEmpty get() = states.size < 2

    /** What is there before an edit. If that is not where the last edit ended, the edits before say nothing about it. */
    fun beforeEdit(before: CharSequence, cursor: Int) {
        reloaded(before, cursor)
        if (states.isEmpty()) states.addLast(State(before.end(), cursor))
    }

    /** The text was read from the app again. Edits are only compared in one unbroken row. */
    fun reloaded(before: CharSequence, cursor: Int) {
        val last = states.lastOrNull() ?: return
        if (last.cursor != cursor || last.before != before.end()) clear()
    }

    fun afterEdit(before: CharSequence, cursor: Int, now: Long) {
        if (states.isEmpty()) return
        val state = State(before.end(), cursor)
        if (states.last().let { it.before == state.before && it.cursor == state.cursor }) return
        states.addLast(state)
        lastEditTime = now
        resent = 0
        if (states.size > MAX_STATES) states.removeFirst()
    }

    /** The app reported its cursor at [cursor]: the first edit that ends there has arrived. */
    fun confirm(cursor: Int) {
        val arrived = (1 until states.size).firstOrNull { states[it].cursor == cursor } ?: return
        repeat(arrived) { states.removeFirst() }
    }

    /**
     * What did not arrive, if the restarted box has exactly the text of an earlier edit. It is offered twice at most: once
     * more if the app restarts again before it arrived, but not forever to an app that takes a letter out on purpose.
     */
    fun missing(actual: CharSequence?, now: Long): Missing? {
        val sent = states.toList()
        val resentBefore = resent
        clear()
        // an empty box was most likely sent or cleared
        if (sent.size < 2 || actual.isNullOrEmpty() || now - lastEditTime > MAX_AGE_MS) return null
        val expected = sent.last()
        val text = actual.end()
        if (text == expected.before) return null
        val arrived = sent.dropLast(1).lastOrNull { it.before == text } ?: return null

        // never make the text shorter: a backspace that got lost is easily pressed again, words are not
        if (expected.cursor < arrived.cursor) return null

        // both are only the end of the text, start where both have it
        val arrivedStart = arrived.cursor - arrived.before.length
        val expectedStart = expected.cursor - expected.before.length
        val start = maxOf(arrivedStart, expectedStart)
        if (resentBefore >= MAX_RESENT || start > arrived.cursor || start > expected.cursor) return null
        val old = arrived.before.substring(start - arrivedStart)
        val new = expected.before.substring(start - expectedStart)
        var same = old.commonPrefixWith(new).length
        if (same > 0 && old[same - 1].isHighSurrogate()) same--
        states.addLast(arrived)
        states.addLast(expected)
        lastEditTime = now
        resent = resentBefore + 1
        return Missing(old.length - same, new.substring(same))
    }

    fun clear() {
        states.clear()
        resent = 0
    }

    private fun CharSequence.end() = takeLast(LENGTH).toString()

    companion object {
        /** Enough to tell one state from another, and longer than any word or swipe that gets lost. */
        const val LENGTH = 200
        private const val MAX_STATES = 40
        private const val MAX_AGE_MS = 3000L
        private const val MAX_RESENT = 2
    }
}
