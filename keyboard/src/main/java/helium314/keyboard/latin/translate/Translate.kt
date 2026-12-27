// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.translate

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import java.util.Locale

/** Translates a text when the person asks for it. The app provides the [service]. */
object Translate {
    sealed interface Answer {
        class Done(val text: String) : Answer
        /** [fix] opens the screen where the person can solve it, null if there is none */
        class Failed(val message: String, val fix: Runnable? = null) : Answer
    }

    fun interface Service {
        /** Takes the text and the English name of the language. Answers on the main thread, unless the returned action cancelled it before. */
        fun translate(context: Context, text: String, language: String, done: (Answer) -> Unit): Runnable
    }

    @Volatile
    var service: Service? = null

    /** What to translate. Text that was typed goes back into its box, copied text is only for reading. */
    class Source(val text: String, val copied: Boolean, val selection: Boolean = false)

    class Undo(val before: String, val after: String)

    /** The selection, else what is in the box, else what was copied. */
    fun source(selected: String?, typed: String?, copied: String?): Source? = when {
        !selected.isNullOrBlank() -> Source(selected, copied = false, selection = true)
        !typed.isNullOrBlank() -> Source(typed, copied = false)
        !copied.isNullOrBlank() -> Source(copied, copied = true)
        else -> null
    }

    /** What copied text is translated to: the phone's own language. */
    fun ownLanguage(): String = Locale.forLanguageTag(Resources.getSystem().configuration.locales[0].toLanguageTag()).language

    /** What typed text is translated to: the language used last. */
    fun lastLanguage(prefs: SharedPreferences): String = prefs.getString(Settings.PREF_TRANSLATE_TO, null) ?: Defaults.PREF_TRANSLATE_TO

    /** The languages by their code, [first] at the start and then the most spoken ones. */
    fun languages(context: Context, first: String): List<String> {
        val all = context.resources.getStringArray(R.array.translate_language_codes).filter { it.length in 2..3 }.distinct()
        return (listOf(first) + all).distinct()
    }

    fun nameOf(code: String, shownIn: Locale = Locale.getDefault()): String =
        Locale.forLanguageTag(code).getDisplayLanguage(shownIn).replaceFirstChar { it.titlecase(shownIn) }

    /** The longest text that is sent at once. */
    const val MAX_CHARS = 5000
}
