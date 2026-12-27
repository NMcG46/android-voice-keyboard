// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.details

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.SuggestedWords
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.typed.LastTyped
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Remembers the email addresses, user names, phone numbers and street addresses that are typed, and offers them whole
 * after a letter or two. They stay in one file on the phone. Passwords, codes, cards and blocked apps
 * are left out. Boxes are read away from the main thread, and the file is only written when something was used.
 */
class MyDetails(private val ims: LatinIME) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("MyDetails", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val worker = Handler(thread.looper)

    // worker thread only
    private var loaded = false
    private val inBox = DetailsInBox()
    private var leftBehind: LeftBehind? = null

    // main thread only
    private var connection: InputConnection? = null
    private var kind = BoxKind(emptySet(), false)
    private var typed = ""
    private var appOfBox: String? = null
    private var deletedAt = 0L
    private var shown: List<Pair<SuggestedWordInfo, Offer>> = emptyList()

    /** Most used first. Replaced as a whole, so any thread can read it. */
    @Volatile
    var known: List<Detail> = emptyList()
        private set

    private val look = Runnable { read() }

    fun onBoxOpened(info: EditorInfo?, again: Boolean) {
        if (again && connection != null) {
            connection = ims.currentInputConnection ?: return
            return onChanged()
        }
        onBoxLeft()
        if (info == null || !mayUse(info)) return
        if (InputTypeUtils.isAnyPasswordInputType(info.inputType)) return keepAccountName(info.packageName)
        val opened = ims.currentInputConnection ?: return
        val box = BoxKind.of(info)
        if (box.asked.isEmpty() && !box.free) return
        connection = opened
        appOfBox = info.packageName
        kind = box
        worker.post {
            val first = !loaded
            load()
            inBox.open(textOf(opened) ?: "", box)
            if (first && known.isNotEmpty()) main.post { if (connection != null) ims.refreshDetails() } // the app may have started the box anew by now
        }
    }

    private class LeftBehind(val name: String, val app: String?, val at: Long)

    /** Few boxes say that they want a user name, but the one right before a password holds it. */
    private fun keepAccountName(app: String?) {
        worker.post {
            val left = leftBehind ?: return@post
            leftBehind = null
            if (left.app == app && SystemClock.uptimeMillis() - left.at < SIGN_IN_MS) use(listOf(left.name to Detail.Kind.USERNAME))
        }
    }

    /** The text or the cursor moved. */
    fun onChanged() {
        if (connection == null) return
        val before = beforeCursor()
        if (before.isNotEmpty()) typed = before
        main.removeCallbacks(look)
        main.postDelayed(look, if (before.isEmpty()) 0 else READ_MS)
    }

    /** The keyboard itself is taking text away, so it wasn't sent. */
    fun onDeleting() { deletedAt = SystemClock.uptimeMillis() }

    fun onBoxLeft() {
        main.removeCallbacks(look)
        shown = emptyList()
        if (connection == null) return
        connection = null
        kind = BoxKind(emptySet(), false)
        val last = typed
        typed = ""
        val app = appOfBox
        worker.post {
            leftBehind = inBox.accountName(last)?.let { LeftBehind(it, app, SystemClock.uptimeMillis()) }
            use(inBox.leave(last))
        }
    }

    private fun read() {
        val here = connection ?: return
        val last = typed
        val byHand = SystemClock.uptimeMillis() - deletedAt < BY_HAND_MS
        worker.post {
            val text = textOf(here) ?: return@post
            use(inBox.see(text, last, byHand))
            if (text.isBlank()) main.post { if (connection === here && typed == last) typed = "" }
        }
    }

    private fun beforeCursor() = ims.mInputLogic.connection.getTextBeforeCursor(BEFORE, 0)?.toString() ?: ""

    /** Whether the cursor is in something only a detail or an ending can finish. */
    val isInEmail get() = connection != null && Details.isInEmail(beforeCursor())

    /** Whether the box is only for an email address, a user name or a phone number. */
    val isInBoxForOne get() = kind.asked.isNotEmpty() && Detail.Kind.ADDRESS !in kind.asked

    /**
     * What to show above the keys instead of [words]: the details alone where the box asks for one or an address is being
     * typed, otherwise one of them among the words. Null if there is nothing to offer.
     */
    fun with(words: SuggestedWords): SuggestedWords? {
        shown = emptyList()
        if (connection == null) return null
        val before = beforeCursor()
        val offers = Details.offers(before, kind, known)
        if (offers.isEmpty()) return null
        val alone = kind.asked.isNotEmpty() || Details.isInEmail(before) || words.isEmpty || words.isPunctuationSuggestions
        val picked = offers.take(if (alone) MOST_ALONE else 1).map { offer ->
            SuggestedWordInfo(offer.text, "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_HARDCODED, Dictionary.DICTIONARY_HARDCODED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE, offer.ending) to offer
        }
        shown = picked
        if (alone) return DetailChoices(picked.mapTo(ArrayList()) { it.first })
        val list = ArrayList<SuggestedWordInfo>()
        for (i in 0..<words.size()) list.add(words.getInfo(i))
        // the third place: the best word and the runner-up stay where they are
        val typedIsLeftOut = words.mInputStyle == SuggestedWords.INPUT_STYLE_TYPING || words.mInputStyle == SuggestedWords.INPUT_STYLE_TAIL_BATCH
        list.add(minOf(if (typedIsLeftOut) 3 else 2, list.size), picked[0].first)
        return SuggestedWords(list, words.mRawSuggestions, words.mTypedWordInfo, words.mTypedWordValid, words.mWillAutoCorrect,
            words.mIsObsoleteSuggestions, words.mInputStyle, words.mSequenceNumber)
    }

    /** @return true if [info] is a detail, which then takes the place of what was typed of it */
    fun pick(info: SuggestedWordInfo): Boolean {
        val offer = shown.find { it.first === info }?.second ?: return false
        // the text may have moved on since it was shown
        val now = Details.offers(beforeCursor(), kind, known).find { it.text == offer.text } ?: return true
        ims.mInputLogic.replaceBeforeCursor(now.replaces, now.text, spaceBeforeNextWord = kind.free)
        return true
    }

    fun isShown(word: String) = shown.any { it.first.mWord == word && it.second.ending == null }

    fun remove(text: String) {
        known = known.filter { it.text != text }
        worker.post {
            load()
            known = known.filter { it.text != text }
            save()
        }
    }

    fun clear() {
        known = emptyList()
        worker.post {
            loaded = true
            known = emptyList()
            save()
        }
    }

    fun close() {
        onBoxLeft()
        thread.quitSafely()
    }

    private fun mayUse(info: EditorInfo): Boolean {
        val values = ims.mSettings.current
        if (!values.mKeepDetails) {
            if (known.isNotEmpty()) clear() // turned off means that nothing stays
            return false
        }
        return !values.mUserWantsIncognito && info.packageName != null && info.packageName != ims.packageName
            && LastTyped.isAllowedApp(info.packageName) && ims.getSystemService(UserManager::class.java).isUserUnlocked
    }

    private fun textOf(connection: InputConnection): String? = try {
        val before = connection.getTextBeforeCursor(LONGEST, 0)
        val after = connection.getTextAfterCursor(LONGEST, 0)
        if (before == null || after == null) null else "$before${connection.getSelectedText(0) ?: ""}$after"
    } catch (_: RuntimeException) { null } // some apps throw from here

    private fun use(found: List<Pair<String, Detail.Kind>>) {
        if (found.isEmpty()) return
        load()
        known = Details.used(known, found, System.currentTimeMillis())
        save()
    }

    private fun load() {
        if (loaded) return
        loaded = true
        known = read(ims)
    }

    private fun save() = write(ims, known)

    /** Laid out like the choices of a held key: the first one in the middle, and nothing is corrected. */
    private class DetailChoices(list: ArrayList<SuggestedWordInfo>) : SuggestedWords(list, null, null, false, false, false,
        INPUT_STYLE_APPLICATION_SPECIFIED, NOT_A_SEQUENCE_NUMBER) {
        override fun getWordCountToShow() = size()
    }

    companion object {
        private const val READ_MS = 400L
        private const val BY_HAND_MS = 3000L
        private const val SIGN_IN_MS = 60_000L
        private const val BEFORE = 200
        private const val LONGEST = 2000
        private const val MOST_ALONE = 3

        // not part of backups
        private fun fileOf(context: Context) = File(context.noBackupFilesDir, "my_details.json")

        /** What was kept, also while the keyboard isn't running. Reads the file. */
        fun read(context: Context): List<Detail> = try {
            val list = JSONArray(fileOf(context).readText())
            List(list.length()) {
                val one = list.getJSONObject(it)
                Detail(one.getString("text"), Detail.Kind.valueOf(one.getString("kind")), one.getInt("uses"), one.getLong("last"))
            }
        } catch (_: Exception) { emptyList() }

        private fun write(context: Context, details: List<Detail>) {
            val file = fileOf(context)
            try {
                if (details.isEmpty()) {
                    file.delete()
                    return
                }
                val list = JSONArray()
                for (it in details) list.put(JSONObject().put("text", it.text).put("kind", it.kind.name).put("uses", it.uses).put("last", it.lastUse))
                val fresh = File(file.path + ".new")
                fresh.writeText(list.toString())
                fresh.renameTo(file)
            } catch (e: java.io.IOException) {
                Log.w("MyDetails", "could not save", e)
            }
        }

        /** Forgets [text], also while the keyboard isn't running. */
        fun remove(context: Context, running: MyDetails?, text: String) =
            running?.remove(text) ?: write(context, read(context).filter { it.text != text })

        fun deleteAll(context: Context, running: MyDetails?) {
            running?.clear()
            fileOf(context).delete()
        }
    }
}
