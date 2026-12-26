// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.gif

import android.content.Context
import androidx.core.content.edit
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.json.JSONArray

/** The GIFs and stickers sent last, on this phone only. */
object GifRecentManager {
    private const val PREF_GIF_RECENTS = "pref_gif_recents"
    private const val MAX_RECENTS = 40

    fun getRecents(context: Context): List<Gif> {
        val saved = context.prefs().getString(PREF_GIF_RECENTS, null) ?: return emptyList()
        val array = runCatching { JSONArray(saved) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let { Gif.fromJson(it) } }
    }

    fun addRecent(context: Context, gif: Gif) {
        if (Settings.getValues().mIncognitoModeEnabled) return
        val recents = (listOf(gif) + getRecents(context).filterNot { it.id == gif.id }).take(MAX_RECENTS)
        context.prefs().edit { putString(PREF_GIF_RECENTS, JSONArray(recents.map { it.toJson() }).toString()) }
    }
}
