// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.typed

/** The last few texts that were typed, latest first, and the one in the current box. Used from one thread. */
class TypedTexts(saved: List<String> = emptyList()) {
    private val kept = saved.toMutableList()
    val texts: List<String> get() = kept.toList()

    /** The fullest and the current version of the box's text. */
    private var longest = ""
    private var latest = ""
    private var changed = false
    /** What was already kept of this text, so its newer version takes the place of the older one. */
    private var keptOfBox: String? = null

    /** A box with [text] in it was opened. */
    fun open(text: String) = startOver(text)

    /** The box now holds [text]. Returns the text that got lost if the box is empty now, and it is worth bringing back. */
    fun see(text: String): String? {
        if (text == latest) return null
        changed = true
        val lost = text.isBlank() || longest.length - text.length >= BIG_LOSS && text.length < longest.length / 2
        if (!lost) {
            latest = text
            if (!longest.startsWith(text)) longest = text
            return null
        }
        keep(whole())
        val kept = keptOfBox
        when {
            text.isBlank() -> startOver("")
            longest.startsWith(text) -> latest = text // still being deleted
            else -> startOver(text).also { changed = true }
        }
        return kept?.takeIf { text.isBlank() }
    }

    /** The box is left with its text. Text that nobody changed here is not kept. Returns the kept text if it was still there. */
    fun leave(): String? {
        if (changed) keep(if (keptOfBox == longest) longest else latest)
        val left = keptOfBox?.takeIf { latest.isNotBlank() }
        startOver("")
        return left
    }

    /** Keeps the box's [text] as it is, because something other than typing is about to replace it. */
    fun replaced(text: String) {
        keep(text)
        startOver(text)
    }

    /** Text that was only taken away from the end was whole before that, otherwise the last version counts. */
    private fun whole() = if (longest.startsWith(latest)) longest else latest

    /** Moves [text] to the top, because it was used again. */
    fun use(text: String) {
        if (kept.remove(text)) kept.add(0, text)
    }

    fun remove(text: String) { kept.remove(text) }

    fun clear() {
        kept.clear()
        startOver("")
    }

    private fun startOver(text: String) {
        longest = text
        latest = text
        changed = false
        keptOfBox = null
    }

    private fun keep(text: String) {
        if (!isWorthKeeping(text)) return
        val older = keptOfBox
        if (older != null && (text.startsWith(older) || older.startsWith(text))) kept.remove(older)
        // the same text, written further after coming back to the box
        if (kept.firstOrNull()?.let(text::startsWith) == true) kept.removeAt(0)
        kept.remove(text)
        kept.add(0, text)
        while (kept.size > MOST) kept.removeAt(kept.lastIndex)
        keptOfBox = text
    }

    companion object {
        const val MOST = 5
        private const val BIG_LOSS = 12
        private const val SHORTEST = 4

        /** Not a few letters, and not codes, card or phone numbers. */
        fun isWorthKeeping(text: String): Boolean {
            val trimmed = text.trim()
            return trimmed.length >= SHORTEST && trimmed.any { it.isLetter() }
                && trimmed.count { it.isDigit() } < trimmed.length / 2
        }

        /** Whether the screen shows [text], such as in the bubble of a message that was sent. */
        fun isShown(text: String, screen: String): Boolean {
            val start = plain(text).take(40)
            return start.isNotEmpty() && plain(screen).contains(start)
        }

        private fun plain(text: String) = text.filter { it.isLetterOrDigit() }.lowercase()
    }
}
