// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import helium314.keyboard.latin.LatinIME

/**
 * Lets the app learn from what the user changes in dictated words, by typing or by tapping a suggestion.
 * Reads the box only after the editor reports a change, so it costs nothing while nobody types.
 */
class CorrectionWatch(private val ims: LatinIME) {
    private val handler = Handler(Looper.getMainLooper())
    private var watched: KeyboardDictation.Corrections? = null
    private var editor: String? = null
    private var checkPending = false
    private val check = Runnable {
        checkPending = false
        handler.removeCallbacks(quiet)
        if (watched?.check() == true) handler.postDelayed(quiet, QUIET_CHECK_MS) else watched = null
    }
    private val quiet: Runnable = Runnable { check.run() }

    /** [said] has just been put into the current box. */
    fun start(said: String) {
        finish()
        val info = ims.currentInputEditorInfo
        if (said.isBlank() || VoiceInputManager.isBlockedEditor(info) || ims.mSettings.current.mIncognitoModeEnabled) return
        editor = VoiceInputManager.editorKey(info)
        watched = KeyboardDictation.corrections?.invoke(ims, said, ::read) ?: return
        handler.postDelayed(quiet, QUIET_CHECK_MS)
    }

    /** The text or the cursor moved. */
    fun onChanged() {
        if (watched == null || checkPending) return
        checkPending = true
        handler.postDelayed(check, CHECK_MS)
    }

    /** The box is being left, or its text is about to be changed by the app itself. */
    fun finish() {
        handler.removeCallbacks(check)
        handler.removeCallbacks(quiet)
        checkPending = false
        val ending = watched ?: return
        watched = null
        if (ending.check()) ending.finish()
    }

    /** All of the box's text. Null if it is another box, or too long to compare. */
    private fun read(): String? {
        val info: EditorInfo? = ims.currentInputEditorInfo
        if (VoiceInputManager.editorKey(info) != editor) return null
        val ic = ims.currentInputConnection ?: return null
        val before = ic.getTextBeforeCursor(MOST, 0) ?: return null
        val after = ic.getTextAfterCursor(MOST, 0) ?: return null
        if (before.length >= MOST || after.length >= MOST) return null
        return "$before${ic.getSelectedText(0) ?: ""}$after"
    }

    private companion object {
        const val CHECK_MS = 400L
        /** A little more than the time without changes after which the app stops watching. */
        const val QUIET_CHECK_MS = 41_000L
        const val MOST = 4000
    }
}
