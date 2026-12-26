package com.kafkasl.phonewhisper

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/** A text box that can be read and rewritten as a whole. */
interface TextBox {
    data class Content(val text: String, val selectionStart: Int, val selectionEnd: Int)

    /** Null when the box is gone or won't say what it holds. */
    fun read(): Content?
    fun write(text: String, cursor: Int): Boolean
}

/** The box in another app, reached through accessibility. */
class NodeTextBox(
    private var node: AccessibilityNodeInfo,
    /** Finds the box again when the app has rebuilt its screen, which some do on every change. */
    private val findAgain: () -> AccessibilityNodeInfo? = { null }
) : TextBox {
    override fun read(): TextBox.Content? {
        if (!node.refresh()) node = findAgain() ?: return null
        if (node.isShowingHintText) return TextBox.Content("", 0, 0)
        val text = node.text?.toString() ?: return null
        val start = node.textSelectionStart.takeIf { it in 0..text.length } ?: text.length
        val end = node.textSelectionEnd.takeIf { it in 0..text.length } ?: start
        return TextBox.Content(text, minOf(start, end), maxOf(start, end))
    }

    override fun write(text: String, cursor: Int): Boolean {
        val set = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, set)) return false
        // Apps put the cursor at the end by themselves, so only say so when it belongs somewhere else.
        if (cursor < text.length) {
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
            })
        }
        return true
    }
}

/**
 * Shows words in the message box while they are being spoken, then swaps them for the finished text.
 * Whatever was in the box before and after the cursor stays. If the person types meanwhile, it stops
 * touching the box, so their typing always wins. Safe to use from any thread.
 */
class LiveTyper(private val box: TextBox, private val clock: () -> Long = System::currentTimeMillis) {
    enum class Result { DONE, NOTHING_TYPED, BOX_CHANGED }

    private val start = box.read()
    private val before = start?.run { text.substring(0, selectionStart) }.orEmpty()
    private val after = start?.run { text.substring(selectionEnd) }.orEmpty()
    @Volatile private var stopped = start == null
    /** What the box should hold now, and what it held lately, for apps that apply changes late. */
    private var expected = start?.text.orEmpty()
    private val replaced = ArrayDeque<Pair<String, Long>>()
    private var strangeSince: Long? = null
    /** Live words that arrive late never replace the finished text. */
    private var finished = false
    @Volatile private var typed = ""

    /** True once this box can't be written to, so the words have to be shown somewhere else. */
    val hasStopped get() = stopped
    val isTyping get() = typed.isNotEmpty() && !stopped

    @Synchronized fun update(words: String) {
        if (stopped || finished || words.isBlank()) return
        val piece = Cleanup.withLeadingSpace(before, before.length, words.trim())
        if (piece == typed) return
        if (untouched(box.read()?.text)) {
            strangeSince = null
            if (!put(piece)) stopped = true
            return
        }
        // Apps can be slow to show a change. Leave the box alone meanwhile, and give up only if it stays different.
        val since = strangeSince ?: clock().also { strangeSince = it }
        if (clock() - since >= GIVE_UP_MS) stopped = true
    }

    /** Leaves [text] in the box in place of the live words. */
    @Synchronized fun finish(text: String): Result {
        finished = true
        if (typed.isEmpty()) return Result.NOTHING_TYPED
        return if (swap(Cleanup.withLeadingSpace(before, before.length, text.trim()))) Result.DONE else Result.BOX_CHANGED
    }

    /** Swaps in a better version of words that are already there, unless the person has touched the box since. */
    @Synchronized fun polish(text: String): Boolean {
        val piece = Cleanup.withLeadingSpace(before, before.length, text.trim())
        if (typed.isEmpty() || piece.isBlank()) return false
        return piece == typed || same(box.read()?.text ?: return false, expected) && put(piece)
    }

    fun now(): String? = box.read()?.text

    /**
     * Puts in the whole text once it is known after all, which can be minutes later. The box must still read [seen],
     * so nobody is typing in it right now. Text around the dictation stays, and so does the cursor.
     */
    @Synchronized fun restore(text: String, seen: String): Boolean {
        val now = box.read() ?: return false
        if (now.text != seen) return false
        if (same(now.text, expected)) return put(Cleanup.withLeadingSpace(before, before.length, text.trim()))
        // A few words could turn up in some other message by chance.
        val at = if (Heard.wordsOf(typed).size < 5) -1 else now.text.indexOf(typed)
        if (at < 0 || at != now.text.lastIndexOf(typed)) return false
        val end = at + typed.length
        val piece = Cleanup.withLeadingSpace(now.text.substring(0, at), at, text.trim())
        val cursor = if (now.selectionEnd >= end) now.selectionEnd + piece.length - typed.length else minOf(now.selectionEnd, at + piece.length)
        return box.write(now.text.replaceRange(at, end, piece), cursor).also { if (it) typed = piece }
    }

    /** Puts the box back as it was. */
    @Synchronized fun cancel() {
        if (typed.isNotEmpty()) swap("")
        stopped = true
    }

    private fun swap(piece: String): Boolean {
        val now = box.read()?.text ?: return false
        if (untouched(now)) {
            if (piece.isEmpty()) return box.write(start!!.text, start.selectionEnd).also { typed = "" }
            return put(piece)
        }
        // The person edited around the live words. Change just those words, if they are still there once.
        val at = now.indexOf(typed)
        if (at < 0 || at != now.lastIndexOf(typed)) return false
        val done = box.write(now.replaceRange(at, at + typed.length, piece), at + piece.length)
        if (done) typed = piece
        return done
    }

    private fun put(piece: String): Boolean {
        val whole = before + piece + after
        if (!box.write(whole, before.length + piece.length)) return false
        replaced.addLast(expected to clock())
        while (replaced.size > 20) replaced.removeFirst()
        expected = whole
        typed = piece
        return true
    }

    private fun untouched(now: String?): Boolean {
        if (now == null) return false
        if (same(now, expected)) return true
        // A box that is back to how it began has probably been sent, so that only counts for a moment.
        return replaced.any { (text, at) ->
            same(now, text) && clock() - at < if (text == start?.text) SETTLE_MS else LATE_MS
        }
    }

    private companion object {
        const val SETTLE_MS = 500L
        const val LATE_MS = 1500L
        const val GIVE_UP_MS = 1200L
    }

    /** Some apps trim the ends or swap ordinary spaces for special ones. */
    private fun same(a: String, b: String) = plain(a) == plain(b)
    private fun plain(s: String) = s.replace('\u00A0', ' ').trim()
}
