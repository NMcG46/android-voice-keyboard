// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.view.inputmethod.EditorInfo
import helium314.keyboard.latin.settings.SettingsValues

/**
 * Why the last text boxes did or did not get suggested words, for "Copy report". Only the kind of box and how often
 * words were offered, never what was written or offered. Kept in memory, without password and private boxes.
 */
object WordBoxes {
    private const val KEPT = 6

    private class Box(val app: String, val kind: String, val why: String) {
        var typing = 0
        var next = 0
    }

    private val boxes = ArrayDeque<Box>()
    private var open: Box? = null

    @Synchronized
    fun opened(editor: EditorInfo, values: SettingsValues, hasWords: Boolean) {
        val box = values.mInputAttributes
        if (box.mIsPasswordField || values.mIncognitoModeEnabled) {
            open = null
            return
        }
        val why = when {
            !values.needsToLookupSuggestions() -> "no words: " + if (box.mShouldShowSuggestions) "turned off" else "the box asks for none"
            !hasWords -> "word list not loaded yet"
            !values.isSuggestionsEnabledPerUserSettings() -> "words only used to correct"
            box.mShouldShowSuggestions -> "words on"
            else -> "words on, although the box asks for none"
        }
        val kind = "0x%x".format(editor.inputType)
        val app = editor.packageName ?: "?"
        val before = boxes.find { it.app == app && it.kind == kind && it.why == why }
        if (before != null) boxes.remove(before)
        open = (before ?: Box(app, kind, why)).also { boxes.addFirst(it) }
        while (boxes.size > KEPT) boxes.removeLast()
    }

    @Synchronized
    fun offered(whileTyping: Boolean) {
        open?.let { if (whileTyping) it.typing++ else it.next++ }
    }

    /** One line per box, newest first. [withApps] false leaves out which apps they are in. */
    @Synchronized
    fun summary(withApps: Boolean): List<String> = boxes.map {
        "Text box ${if (withApps) it.app + " " else ""}${it.kind}: ${it.why}, offered ${it.typing} times while typing and ${it.next} times for the next word"
    }

    @Synchronized
    internal fun clear() {
        boxes.clear()
        open = null
    }
}
