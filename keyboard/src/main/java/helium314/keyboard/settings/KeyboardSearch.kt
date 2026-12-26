// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import android.content.Intent

/** The keyboard's settings for the search of the app around it. */
object KeyboardSearch {
    /** [words] are lower case, [screen] and [setting] say where it is. */
    class Entry(val title: String, val words: List<String>, val screen: String, val setting: String?) {
        /** Opens the page, scrolls to the setting and lights it up. */
        fun intent(context: Context): Intent = Intent(context, SettingsActivity::class.java)
            .putExtra(SCREEN, screen).putExtra(SETTING, setting)
    }

    internal const val SCREEN = "screen"
    internal const val SETTING = "setting"

    /** Everything that can be found. It reads all titles, so keep the list instead of asking for each letter. */
    fun entries(context: Context): List<Entry> {
        val container = SettingsContainer(context)
        val pages = container.pages.map { (title, destination) -> Entry(title, title.lowercase().split(' '), destination, null) }
        val settings = container.all.mapNotNull { setting ->
            val screen = container.screenOf(setting.key)?.takeIf { it != SettingsDestination.Debug } ?: return@mapNotNull null
            val words = setting.titleWords + setting.descriptionWords.orEmpty() + container.keywords[setting.key].orEmpty()
            Entry(setting.title, words.distinct(), screen, setting.key)
        }
        return (pages + settings).filter { it.title.isNotBlank() }.distinctBy { it.title to it.screen }
    }
}
