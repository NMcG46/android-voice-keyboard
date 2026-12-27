// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.typed

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.suggestions.Conversation
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.KeptFile
import helium314.keyboard.latin.utils.Log
import org.json.JSONArray
import java.io.File

/**
 * Keeps what was typed last, so it can be brought back when a box gets cleared. It is not the clipboard and never
 * touches it. Passwords, private boxes and blocked apps are left out, and nothing leaves the phone.
 * Boxes are read away from the main thread, and the file is only written when a text is kept, not while typing.
 */
class LastTyped(private val ims: LatinIME) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("LastTyped", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val worker = Handler(thread.looper)

    // worker thread only
    private var texts: TypedTexts? = null
    private var written: List<String>? = null

    // main thread only
    private var box: Box? = null
    private var readPending = false
    private var deletedAt = 0L

    /** The latest texts first. Main thread. */
    var recent: List<String> = emptyList()
        private set

    /** The text to offer above the keys because its box was just cleared. Main thread. */
    var offer: String? = null
        private set

    private class Box(val app: String, var connection: InputConnection)

    private val look = Runnable {
        readPending = false
        read()
    }

    /** [again]: the app only started the same box anew, as some do when they empty it. */
    fun onBoxOpened(info: EditorInfo?, again: Boolean) {
        val same = box
        if (again && same != null && info != null && mayKeep(info)) {
            same.connection = ims.currentInputConnection ?: return
            return onChanged()
        }
        onBoxLeft()
        val app = info?.packageName ?: return
        if (!mayKeep(info)) return
        val connection = ims.currentInputConnection ?: return
        val opened = Box(app, connection)
        box = opened
        worker.post {
            val text = textOf(connection) ?: ""
            loaded().open(text)
            publish()
            val last = texts?.texts?.firstOrNull()
            main.post { if (box === opened && text.isBlank() && last != null && isFresh(last, app)) offerUnlessSent(last, opened) }
        }
    }

    /** The text or the cursor moved. */
    fun onChanged() {
        if (box == null || readPending) return
        readPending = true
        main.postDelayed(look, READ_MS)
    }

    /** The keyboard itself is taking text away, so it wasn't sent. */
    fun onDeleting() { deletedAt = SystemClock.uptimeMillis() }

    fun onBoxLeft() {
        main.removeCallbacks(look)
        offer = null
        if (box == null) return
        read()
        val app = box?.app
        box = null
        readPending = false
        worker.post {
            // only what was still in the box: a sent message left it empty, and must not come up in the next chat
            val unsent = loaded().leave()
            publish()
            save()
            main.post { leftOff = unsent?.let { LeftOff(it, app, SystemClock.uptimeMillis()) } }
        }
    }

    private class LeftOff(val text: String, val app: String?, val at: Long)
    private var leftOff: LeftOff? = null
    private fun isFresh(text: String, app: String) =
        leftOff?.let { it.text == text && it.app == app && SystemClock.uptimeMillis() - it.at < OFFER_AGAIN_MS } == true

    private fun read() {
        val here = box ?: return
        val connection = here.connection
        val byHand = SystemClock.uptimeMillis() - deletedAt < BY_HAND_MS
        worker.post {
            val text = textOf(connection) ?: return@post
            val lost = loaded().see(text)
            if (lost != null) save()
            publish()
            main.post {
                if (box !== here) return@post
                if (text.isNotBlank()) withdraw()
                else if (lost != null) {
                    main.postDelayed({ offerUnlessSent(lost, here, byHand) }, SENT_MS)
                }
            }
        }
    }

    /** A message that was sent also leaves an empty box. Then the screen shows it, and nothing is offered. */
    private fun offerUnlessSent(text: String, here: Box, byHand: Boolean = false) {
        if (box !== here) return
        val reader = Conversation.reader.takeIf { ims.mSettings.current.mFollowConversation }
        if (!byHand) {
            reader?.invoke(here.app) { screen ->
                if (!TypedTexts.isShown(text, screen)) main.post { show(text, here) }
            }
            return
        }
        // the delete key was used, but maybe only to fix a slip before sending. The screen tells, and when it
        // can't be read the text is offered, as it was most likely deleted.
        var sent = false
        reader?.invoke(here.app) { screen ->
            val shown = TypedTexts.isShown(text, screen)
            main.post { sent = shown }
        }
        main.postDelayed({ if (!sent) show(text, here) }, SCREEN_MS)
    }

    private fun show(text: String, here: Box) {
        if (box !== here || !ims.isInputViewShown || text !in recent) return
        // something was typed in the meantime
        if (!ims.currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty()) return
        offer = text
        ims.tryShowExternalSuggestion()
    }

    private fun withdraw() {
        if (offer == null) return
        offer = null
        if (ims.isExternalSuggestionVisible) ims.removeExternalSuggestions()
    }

    /** Puts [text] back into the current box. */
    fun bringBack(text: String) {
        dismissOffer()
        ims.onTextInput(text)
        worker.post { loaded().use(text); publish(); save() }
    }

    /** The keyboard is about to replace the box's [text]. */
    fun beforeReplacing(text: String) {
        if (box != null) worker.post { loaded().replaced(text); publish(); save() }
    }

    /** Something else has the place above the keys, and this isn't offered afterwards either. */
    fun standDown() {
        leftOff = null
        offer = null
    }

    fun dismissOffer() {
        leftOff = null
        withdraw()
    }

    fun remove(text: String) {
        recent = recent - text
        if (offer == text) dismissOffer()
        worker.post { loaded().remove(text); publish(); save() }
    }

    fun clear() {
        recent = emptyList()
        dismissOffer()
        worker.post { loaded().clear(); publish(); save() }
    }

    fun close() {
        onBoxLeft()
        thread.quitSafely()
    }

    private fun mayKeep(info: EditorInfo): Boolean {
        val values = ims.mSettings.current
        if (!values.mKeepLastTyped) {
            clear() // turned off means that nothing stays
            return false
        }
        return !values.mIncognitoModeEnabled && isOrdinaryBox(info) && info.packageName != ims.packageName
            && isAllowedApp(info.packageName) && ims.getSystemService(UserManager::class.java).isUserUnlocked
    }

    private fun textOf(connection: InputConnection): String? = try {
        val before = connection.getTextBeforeCursor(LONGEST, 0)
        val after = connection.getTextAfterCursor(LONGEST, 0)
        if (before == null || after == null) null else "$before${connection.getSelectedText(0) ?: ""}$after"
    } catch (_: RuntimeException) { null } // some apps throw from here

    private fun loaded(): TypedTexts = texts ?: run {
        val saved = KeptFile.read(file()) { text -> JSONArray(text).let { list -> List(list.length()) { list.getString(it) } } }.orEmpty()
        written = saved
        TypedTexts(saved).also { texts = it }
    }

    private fun publish() {
        val now = loaded().texts
        main.post { recent = now }
    }

    private fun save() {
        val now = loaded().texts
        if (now == written) return
        try {
            val file = file()
            if (now.isEmpty()) KeptFile.delete(file) else KeptFile.write(file, JSONArray(now).toString())
            written = now
        } catch (e: java.io.IOException) {
            Log.w("LastTyped", "could not save", e)
        }
    }

    // not part of backups
    private fun file() = fileOf(ims)

    companion object {
        private fun fileOf(context: Context) = File(context.noBackupFilesDir, "last_typed.json")

        /** Deletes what was kept, also while the keyboard isn't running. */
        fun deleteAll(context: Context, running: LastTyped?) {
            running?.clear()
            KeptFile.delete(fileOf(context))
        }

        /** Whether text typed in this app may be kept. The app that contains the keyboard decides. */
        @Volatile
        var isAllowedApp: (appPackage: String) -> Boolean = { true }

        /** Words only: no passwords, numbers, addresses or web links. */
        fun isOrdinaryBox(info: EditorInfo): Boolean {
            val type = info.inputType
            if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT || InputTypeUtils.isAnyPasswordInputType(type)) return false
            if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return false
            return when (type and InputType.TYPE_MASK_VARIATION) {
                InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_FILTER -> false
                else -> true
            }
        }

        private const val READ_MS = 400L
        private const val SENT_MS = 1500L
        private const val SCREEN_MS = 700L
        private const val BY_HAND_MS = 3000L
        private const val OFFER_AGAIN_MS = 10 * 60_000L
        private const val LONGEST = 5000
    }
}
