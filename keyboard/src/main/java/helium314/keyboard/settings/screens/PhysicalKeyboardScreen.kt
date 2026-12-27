/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.settings.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.preferences.SwitchPreference

@Composable
fun PhysicalKeyboardScreen(onClickBack: () -> Unit) {
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_physical_keyboard),
        settings = listOf(
            Settings.PREF_PHYSICAL_KEYBOARD_LAYOUT,
            Settings.PREF_PHYSICAL_KEY_LONG_PRESS_POPUP,
            Settings.PREF_ENABLE_EMOJI_ALT_PHYSICAL_KEY,
            Settings.PREF_PHYSICAL_KEYBOARD_SUGGESTION_SHORTCUTS,
        )
    )
}

fun createPhysicalKeyboardSettings(context: Context) = listOf(
    Setting(context, Settings.PREF_PHYSICAL_KEYBOARD_LAYOUT, R.string.prefs_physical_keyboard_layout,
        R.string.prefs_physical_keyboard_layout_summary) { setting ->
        val items = listOf(
            stringResource(R.string.physical_keyboard_layout_match_soft) to Defaults.PREF_PHYSICAL_KEYBOARD_LAYOUT,
            stringResource(R.string.physical_keyboard_layout_system_default) to "system_default",
            "AZERTY (French)" to "azerty",
            "QWERTZ (German)" to "qwertz",
            "QWERTY" to "qwerty",
            "Dvorak" to "dvorak",
            "Colemak" to "colemak",
            "Colemak Mod-DH" to "colemak_dh",
            "Workman" to "workman",
            "Bépo (French)" to "bepo",
            "PC QWERTY" to "pcqwerty",
        )
        ListPreference(setting, items, Defaults.PREF_PHYSICAL_KEYBOARD_LAYOUT)
    },
    Setting(context, Settings.PREF_PHYSICAL_KEY_LONG_PRESS_POPUP, R.string.prefs_physical_key_long_press_popup,
        R.string.prefs_physical_key_long_press_popup_summary)
    {
        SwitchPreference(it, Defaults.PREF_PHYSICAL_KEY_LONG_PRESS_POPUP)
    },
    Setting(context, Settings.PREF_ENABLE_EMOJI_ALT_PHYSICAL_KEY, R.string.prefs_enable_emoji_alt_physical_key,
        R.string.prefs_enable_emoji_alt_physical_key_summary)
    {
        SwitchPreference(it, Defaults.PREF_ENABLE_EMOJI_ALT_PHYSICAL_KEY)
    },
    Setting(context, Settings.PREF_PHYSICAL_KEYBOARD_SUGGESTION_SHORTCUTS, R.string.prefs_physical_keyboard_suggestion_shortcuts,
        R.string.prefs_physical_keyboard_suggestion_shortcuts_summary) { setting ->
        val items = listOf(
            stringResource(R.string.physical_keyboard_shortcut_disabled) to "disabled",
            stringResource(R.string.physical_keyboard_shortcut_alt) to "alt",
            stringResource(R.string.physical_keyboard_shortcut_ctrl) to "ctrl",
            stringResource(R.string.physical_keyboard_shortcut_number) to "number",
        )
        ListPreference(setting, items, Defaults.PREF_PHYSICAL_KEYBOARD_SUGGESTION_SHORTCUTS)
    },
)
