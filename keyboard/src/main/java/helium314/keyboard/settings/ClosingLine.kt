// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import helium314.keyboard.latin.R

/** The friendly line at the bottom of a settings page, chosen by the page it is on. */
@Composable
fun ClosingLine() {
    val page = (LocalViewModelStoreOwner.current as? NavBackStackEntry)?.destination?.route?.substringBefore('/')
    Text(
        text = stringResource(lineOf(page)),
        modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 20.dp, bottom = 28.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun lineOf(page: String?): Int = when (page) {
    SettingsDestination.Settings -> R.string.closing_settings
    SettingsDestination.Languages, SettingsDestination.LanguagesList, SettingsDestination.Layouts, "subtype" -> R.string.closing_languages
    SettingsDestination.Appearance, SettingsDestination.AppearanceTheme, SettingsDestination.AppearanceKeys, "colors", "colors_night" ->
        R.string.closing_appearance
    SettingsDestination.MakeItYours -> R.string.closing_yours
    SettingsDestination.AppearanceSize -> R.string.closing_size
    SettingsDestination.AppearanceEmoji -> R.string.closing_emoji
    SettingsDestination.SoundVibration, SettingsDestination.ClickSpeed -> R.string.closing_sound
    SettingsDestination.Preferences -> R.string.closing_preferences
    SettingsDestination.Toolbar -> R.string.closing_toolbar
    SettingsDestination.GestureTyping -> R.string.closing_gestures
    SettingsDestination.TextCorrection -> R.string.closing_correction
    SettingsDestination.Suggestions -> R.string.closing_suggestions
    SettingsDestination.TextExpander -> R.string.closing_text_expander
    SettingsDestination.Dictionaries, SettingsDestination.PersonalDictionaries, "personal_dictionary",
    SettingsDestination.BlockedWords, SettingsDestination.LearnedWords, SettingsDestination.MyDetails -> R.string.closing_words
    SettingsDestination.Storage -> R.string.closing_storage
    SettingsDestination.Advanced -> R.string.closing_advanced
    SettingsDestination.About -> R.string.closing_about
    else -> R.string.closing_other
}
