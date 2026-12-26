// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import androidx.annotation.VisibleForTesting
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.cjk.CjkInputManager
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ScriptUtils

/** Puts what [KeyboardDictation] hears into the text field, live while talking and cleaned up at the end. */
class VoiceInputManager(private val ims: LatinIME) {

    enum class VoiceState { IDLE, CONNECTING_PLUGIN, STARTING_SESSION, RECORDING, PROCESSING_FINAL, ERROR }

    interface VoiceInputListener {
        fun onStateChanged(state: VoiceState)
        fun onHearing(hearing: KeyboardDictation.Hearing)
        fun onError(message: String, retry: Runnable?, fix: Runnable?)
    }

    val isKeepScreenOnLeaseActive: Boolean get() = session != null

    private var state = VoiceState.IDLE
    private var session: KeyboardDictation? = null

    /** the field the dictation was started in: its text goes only there */
    private var sessionEditor: String? = null
    private var sessionEmittedText = ""

    /** The last finished dictation and what it left in the field, in case a fuller result comes later. */
    private var finished: KeyboardDictation? = null
    private var finishedText = ""
    private var finishedEditor: String? = null
    private val corrections = CorrectionWatch(ims)
    private var listener: VoiceInputListener? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun setListener(listener: VoiceInputListener?) {
        this.listener = listener
    }

    fun getState(): VoiceState = state

    fun isRecording(): Boolean = state == VoiceState.RECORDING || state == VoiceState.STARTING_SESSION

    /** A finger is on the mic key. The key makes no key sound: starting has its own, and stopping is quiet. */
    fun onMicTouched() {
        if (voiceKeyActionFor(state, isRecording()) == VoiceKeyAction.START) KeyboardDictation.onMicTouched?.invoke()
    }

    fun startVoice() {
        if (isRecording()) return stopVoice()
        dismissError()
        cancelVoice()
        corrections.finish()
        val editor = ims.currentInputEditorInfo
        if (isBlockedEditor(editor)) {
            listener?.onError(ims.getString(R.string.voice_blocked_in_password), null, null)
            return
        }
        val factory = KeyboardDictation.factory ?: return
        ims.requestShowSelf(0)
        sessionEditor = editorKey(editor)
        sessionEmittedText = ""
        val callbacks = Callbacks()
        val created = factory(ims, describe(editor), callbacks)
        callbacks.owner = created
        session = created
        updateState(VoiceState.STARTING_SESSION)
        if (!created.start() && session === created) session = null
    }

    /** Helps with unclear words, so it stays empty where the keyboard must not learn. */
    private fun describe(editor: EditorInfo?): KeyboardDictation.Field {
        if (editor == null || ims.mSettings.current.mIncognitoModeEnabled) return KeyboardDictation.Field()
        val before = ims.currentInputConnection?.getTextBeforeCursor(MAX_CONTEXT, 0)?.toString().orEmpty()
        return KeyboardDictation.Field(before, editor.packageName.orEmpty())
    }

    fun stopVoice() {
        if (isRecording()) session?.stop()
    }

    /** Ends the dictation and takes back the live text. */
    fun cancelVoice() {
        val running = session
        session = null
        running?.cancel()
        if (running != null) clearComposingText()
        if (state != VoiceState.IDLE) updateState(VoiceState.IDLE)
    }

    /** Gives up on a failed dictation. The live text stays: it is better than nothing. */
    fun dismissError() {
        if (state != VoiceState.ERROR) return
        session?.cancel()
        session = null
        sessionEmittedText = ""
        updateState(VoiceState.IDLE)
    }

    fun release() {
        keepLiveWords()
        cancelVoice()
        corrections.finish()
    }

    /** Only the cancel button may take words back out of the field. */
    private fun keepLiveWords() {
        if (sessionEmittedText.isEmpty()) return
        ims.currentInputConnection?.finishComposingText()
        sessionEmittedText = ""
    }

    private inner class Callbacks : KeyboardDictation.Listener {
        var owner: KeyboardDictation? = null

        /** false for a dictation that was cancelled or replaced meanwhile */
        private val current get() = owner == null || owner === session

        override fun onListening() {
            if (current && state == VoiceState.STARTING_SESSION) updateState(VoiceState.RECORDING)
        }

        override fun onHearing(hearing: KeyboardDictation.Hearing) {
            if (current && state == VoiceState.RECORDING) listener?.onHearing(hearing)
        }

        override fun onPartial(text: String) {
            if (current) syncRecognizedText(text, isFinal = false)
        }

        override fun onWorking() {
            if (current) updateState(VoiceState.PROCESSING_FINAL)
        }

        override fun onNothing() {
            if (!current) return
            keepLiveWords()
            cancelVoice()
        }

        override fun onFinal(text: String) {
            if (!current) return
            val before = sessionEmittedText
            syncRecognizedText(text, isFinal = true)
            finished = owner
            finishedText = if (text.isBlank() || losesWords(before, text.trim())) before else text.trim()
            finishedEditor = sessionEditor
            session = null
            updateState(VoiceState.IDLE)
            corrections.start(finishedText)
            ims.inputLogic.learnDictated(ims.mSettings.current, finishedText)
        }

        override fun onBetter(text: String) {
            if (owner != null && owner === finished && session == null) replaceFinished(text.trim())
        }

        override fun onError(message: String, retry: Boolean, fix: Runnable?) {
            if (!current) return
            val failed = owner
            // live words stay in the field if there is no second chance to get them
            if (!retry) {
                session = null
                sessionEmittedText = ""
            }
            updateState(VoiceState.ERROR)
            // after the state change, which would otherwise clear the message
            mainHandler.post {
                if (state == VoiceState.ERROR) {
                    listener?.onError(message, if (retry) Runnable { if (session === failed) failed?.retry() } else null, fix)
                }
            }
        }
    }

    @VisibleForTesting
    internal fun syncRecognizedText(rawText: String, isFinal: Boolean) {
        val ic = ims.currentInputConnection
        if (ic == null) {
            Log.e(TAG, "syncRecognizedText: InputConnection lost! (ic is null, isFinal=$isFinal)")
            return
        }
        if (session == null && !isFinal) return

        // a restarted input (some web pages) doesn't cancel the dictation: don't write into another field
        val editor = ims.currentInputEditorInfo
        if (!mayDictateInto(sessionEditor, editor)) {
            Log.w(TAG, "syncRecognizedText: field changed, dropping the dictation")
            sessionEmittedText = "" // it is in the previous field, cancelling must not delete from this one
            cancelVoice()
            return
        }
        // the corrections below delete before the cursor: that is the user's own text if the cursor was moved or something was typed
        if (!isOwnTextAtCursor(ic)) {
            Log.w(TAG, "syncRecognizedText: dictated text is not at the cursor, dropping the rest")
            sessionEmittedText = ""
            cancelVoice()
            return
        }

        val trimmed = rawText.trim()

        // If onFinal has empty text (e.g. silence timeout fired after audio stream closed),
        // lock whatever text was already emitted during partials and commit a trailing space.
        // the same goes for a result that lost most of the words that are already in the field
        if (isFinal && (trimmed.isEmpty() || losesWords(sessionEmittedText, trimmed))) {
            if (sessionEmittedText.isNotEmpty()) {
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    ic.commitText(" ", 1)
                } finally {
                    ic.endBatchEdit()
                    sessionEmittedText = ""
                }
            }
            return
        }

        if (trimmed.isEmpty() || losesWords(sessionEmittedText, trimmed)) return
        finishTypedWord(ic)

        val fullTargetText = trimmed
        val current = sessionEmittedText

        // Find longest common prefix between what's in the editor from this utterance and the new target
        var commonPrefixLen = 0
        val minLen = minOf(current.length, fullTargetText.length)
        while (commonPrefixLen < minLen && current[commonPrefixLen] == fullTargetText[commonPrefixLen]) {
            commonPrefixLen++
        }

        val charsToDelete = current.length - commonPrefixLen
        val textToAppend = fullTargetText.substring(commonPrefixLen)

        if (charsToDelete == 0 && textToAppend.isEmpty() && !isFinal) {
            return
        }

        Log.i(TAG, "syncRecognizedText: current=${current.length} chars, target=${fullTargetText.length} chars, commonPrefixLen=$commonPrefixLen, delete=$charsToDelete, append=${textToAppend.length} chars, isFinal=$isFinal")

        ic.beginBatchEdit()
        try {
            if (charsToDelete > 0) {
                ic.deleteSurroundingText(charsToDelete, 0)
            }
            if (textToAppend.isNotEmpty()) {
                // not part of sessionEmittedText, so a correction doesn't delete it
                if (current.isEmpty() && editor?.let { InputTypeUtils.isUriOrEmailType(it.inputType) } != true
                    && needsSpaceBefore(ic.getTextBeforeCursor(2, 0), textToAppend)) {
                    ic.commitText(" ", 1)
                }
                ic.commitText(textToAppend, 1)
            }
            if (isFinal && fullTargetText.isNotEmpty()) {
                ic.finishComposingText()
                ic.commitText(" ", 1)
                sessionEmittedText = ""
            } else {
                sessionEmittedText = fullTargetText
            }
        } finally {
            ic.endBatchEdit()
        }
    }

    /** Swaps in a fuller result, only if the first one still ends at the cursor and nobody is typing. */
    private fun replaceFinished(better: String) {
        val ic = ims.currentInputConnection ?: return
        val shown = finishedText
        if (shown.isEmpty() || better.isEmpty() || better == shown || losesWords(shown, better)) return
        if (editorKey(ims.currentInputEditorInfo) != finishedEditor || isBlockedEditor(ims.currentInputEditorInfo)) return
        if (ims.inputLogic.wordComposer.isComposingWord() || !ic.getSelectedText(0).isNullOrEmpty()) return
        // every character has to be there: this deletes them, and an editor that doesn't tell its text gets no change
        val before = ic.getTextBeforeCursor(shown.length + 1, 0)?.toString()?.replace('\u00a0', ' ')
        if (before != "$shown ") return
        corrections.finish()
        val same = shown.commonPrefixWith(better).length
        ic.beginBatchEdit()
        try {
            ic.deleteSurroundingText(before.length - same, 0)
            ic.commitText(better.substring(same) + " ", 1)
        } finally {
            ic.endBatchEdit()
        }
        finishedText = better
        corrections.start(better)
    }

    /** The text or the cursor in the box moved. */
    fun onFieldChanged() = corrections.onChanged()

    /** A word still being typed is the composing text of the field: committing the dictated text would replace it. */
    private fun finishTypedWord(ic: InputConnection) {
        val cjkManager = CjkInputManager.getInstance(ims)
        if (cjkManager.isComposing) cjkManager.clearComposition(ic)
        if (!ims.inputLogic.wordComposer.isComposingWord()) return
        ims.mHandler.cancelUpdateSuggestionStrip()
        ims.inputLogic.finishInput()
        ims.setNeutralSuggestionStrip() // the suggestions were for that word
    }

    private fun isOwnTextAtCursor(ic: android.view.inputmethod.InputConnection): Boolean {
        val emitted = sessionEmittedText.takeLast(MAX_CHECKED_TEXT)
        return emitted.isEmpty() || endsWithDictated(ic.getTextBeforeCursor(emitted.length, 0), emitted)
    }

    private fun clearComposingText() {
        if (sessionEmittedText.isNotEmpty()) {
            val ic = ims.currentInputConnection
            if (ic != null && mayDictateInto(sessionEditor, ims.currentInputEditorInfo) && isOwnTextAtCursor(ic)) {
                ic.deleteSurroundingText(sessionEmittedText.length, 0)
            }
            sessionEmittedText = ""
        }
    }

    private fun updateState(newState: VoiceState) {
        if (state == newState) return
        state = newState
        listener?.onStateChanged(newState)
    }

    companion object {
        private const val TAG = "VoiceInputManager"

        /** Keeps screen awake only while voice UI is visible and active . */
        internal fun shouldKeepScreenOnForVoice(
            state: VoiceState,
            prefEnabled: Boolean,
            isImeWindowVisible: Boolean,
            isRecordingKeepAliveActive: Boolean
        ): Boolean {
            if (!prefEnabled || !isImeWindowVisible) return false
            return when (state) {
                VoiceState.CONNECTING_PLUGIN,
                VoiceState.STARTING_SESSION,
                VoiceState.PROCESSING_FINAL -> true
                VoiceState.RECORDING -> isRecordingKeepAliveActive
                VoiceState.IDLE,
                VoiceState.ERROR -> false
            }
        }
        enum class VoiceKeyAction { START, STOP, IGNORE }

        /**
         * What a press of the voice key does. While the final text is being recognized it does nothing: starting
         * a new session would cancel this one and drop that text (the cancel button on the strip does it on purpose).
         */
        internal fun voiceKeyActionFor(state: VoiceState, isRecording: Boolean): VoiceKeyAction = when {
            isRecording -> VoiceKeyAction.STOP
            state == VoiceState.PROCESSING_FINAL -> VoiceKeyAction.IGNORE
            else -> VoiceKeyAction.START
        }

        private const val MAX_CHECKED_TEXT = 200
        private const val MAX_CONTEXT = 500

        private const val PUNCTUATION_BEFORE_SPACE = ".!?,;:)…،؛؟।"
        private val scriptsWithoutSpaces =
            listOf(ScriptUtils.SCRIPT_THAI, ScriptUtils.SCRIPT_LAO, ScriptUtils.SCRIPT_KHMER, ScriptUtils.SCRIPT_MYANMAR)

        /**
         * Whether [new] has lost so much of [shown] that something went wrong. Tidying up removes a few words,
         * not half of them. A short message may shrink that much by a spoken correction, such as "scratch that".
         */
        internal fun losesWords(shown: String, new: String): Boolean {
            fun words(text: String) = text.split(' ', '\n').count { it.isNotBlank() }
            val before = words(shown)
            return before >= 25 && words(new) * 2 < before
        }

        /** Whether [dictated] would stick to the word or sentence that ends the text [before] the cursor. */
        internal fun needsSpaceBefore(before: CharSequence?, dictated: String): Boolean {
            if (before.isNullOrEmpty() || dictated.isEmpty()) return false
            val previous = Character.codePointBefore(before, before.length)
            val first = dictated.codePointAt(0)
            if (!Character.isLetterOrDigit(first) || isWrittenWithoutSpaces(first) || isWrittenWithoutSpaces(previous)) return false
            // many Indic words end with a vowel sign, which is a mark and not a letter
            val isMark = Character.getType(previous).let {
                it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt()
            }
            return Character.isLetterOrDigit(previous) || isMark || PUNCTUATION_BEFORE_SPACE.any { it.code == previous }
        }

        private fun isWrittenWithoutSpaces(codePoint: Int) = Character.isIdeographic(codePoint)
            || codePoint in 0x3040..0x30FF // Hiragana, Katakana
            || scriptsWithoutSpaces.any { ScriptUtils.isLetterPartOfScript(codePoint, it) }

        /**
         * Whether the text [before] the cursor is still the [dictated] text. True if the editor doesn't tell its text.
         * Editors may change the case, or return no-break spaces (web pages).
         */
        internal fun endsWithDictated(before: CharSequence?, dictated: String) =
            before.isNullOrEmpty() || before.toString().replace('\u00a0', ' ').endsWith(dictated.replace('\u00a0', ' '), ignoreCase = true)

        internal fun editorKey(info: EditorInfo?): String? = info?.let { "${it.packageName}|${it.fieldId}|${it.inputType}" }

        /** whether dictated text may go into [info], for a dictation started in the field with key [startedIn] */
        internal fun mayDictateInto(startedIn: String?, info: EditorInfo?) =
            !isBlockedEditor(info) && (startedIn == null || editorKey(info) == startedIn)

        fun isBlockedEditor(info: EditorInfo?): Boolean {
            if (info == null) return false
            return InputTypeUtils.isAnyPasswordInputType(info.inputType)
        }
    }
}
