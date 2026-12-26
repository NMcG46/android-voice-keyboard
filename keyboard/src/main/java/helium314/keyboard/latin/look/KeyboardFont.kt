// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.look

import android.content.Context
import android.graphics.Typeface
import androidx.annotation.StringRes
import helium314.keyboard.keyboard.KeyboardLook
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs

/** The fonts for the keys. All but the app's own are on the phone already, so they take no room. */
enum class KeyboardFont(val key: String, @StringRes val title: Int, private val family: String? = null) {
    APP("app", R.string.font_app),
    PHONE("phone", R.string.font_phone, "sans-serif"),
    NARROW("narrow", R.string.font_narrow, "sans-serif-condensed"),
    SERIF("serif", R.string.font_serif, "serif"),
    TYPEWRITER("typewriter", R.string.font_typewriter, "serif-monospace"),
    CODE("code", R.string.font_code, "monospace"),
    PLAYFUL("playful", R.string.font_playful, "casual"),
    SCRIPT("script", R.string.font_script, "cursive"),
    /** a font file the person added */
    OWN("own", R.string.custom_font);

    fun typeface(context: Context, weight: Int): Typeface? {
        val base = when (this) {
            APP -> if (weight >= BOLD) KeyboardLook.current.strongFont(context)?.let { return it } else KeyboardLook.current.font(context)
            OWN -> runCatching { Typeface.createFromFile(Settings.getCustomFontFile(context)) }.getOrNull()
                ?: KeyboardLook.current.font(context)
            else -> Typeface.create(family, Typeface.NORMAL)
        }
        // the app's font already has the usual weight
        return if (weight == Defaults.PREF_LOOK_FONT_WEIGHT) base else Typeface.create(base ?: Typeface.DEFAULT, weight, false)
    }

    /** Some phones leave fonts out and quietly show their usual one instead. */
    private fun exists(context: Context) = when (this) {
        APP, PHONE -> true
        OWN -> Settings.getCustomFontFile(context).exists()
        else -> Typeface.create(family, Typeface.NORMAL) != Typeface.DEFAULT
    }

    companion object {
        const val LIGHT = 300
        const val BOLD = 700

        fun available(context: Context) = entries.filter { it.exists(context) }

        fun picked(context: Context): KeyboardFont {
            val key = context.prefs().getString(Settings.PREF_LOOK_FONT, null)
            // before there was a choice, a font file was used as soon as it was there
            return entries.firstOrNull { it.key == key } ?: if (OWN.exists(context)) OWN else APP
        }

        fun current(context: Context): Typeface? =
            picked(context).typeface(context, context.prefs().getInt(Settings.PREF_LOOK_FONT_WEIGHT, Defaults.PREF_LOOK_FONT_WEIGHT))
    }
}
