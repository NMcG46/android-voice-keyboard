/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.settings.screens

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import helium314.keyboard.settings.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.CategorizedSettingsScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.NextScreenIcon
import helium314.keyboard.settings.SettingsContainer
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.dialogs.TextInputDialog
import helium314.keyboard.settings.dialogs.ListPickerDialog
import helium314.keyboard.settings.preferences.SliderPreference
import helium314.keyboard.settings.preferences.SwitchPreference
import helium314.keyboard.settings.Theme

import helium314.keyboard.settings.preferences.BackupRestorePreference
import helium314.keyboard.settings.previewDark
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import helium314.keyboard.settings.FeedbackManager
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getActivity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import java.util.Locale


@Composable
fun AdvancedSettingsScreen(
    onClickBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val activity = ctx.getActivity() as? SettingsActivity
    val prefChanged = (activity?.prefChanged ?: MutableStateFlow(0)).collectAsState()


    val items = remember(prefChanged.value) {
        listOfNotNull(
            Settings.PREF_ALWAYS_INCOGNITO_MODE,
            Settings.PREF_AUTOMATION_BROADCASTS,
            Settings.PREF_DISABLE_NETWORK,
            SettingsWithoutKey.APP_QUIRKS,
            SettingsWithoutKey.BACKGROUND_SERVICES,
            SettingsWithoutKey.BACKUP_RESTORE,
            if (BuildConfig.DEBUG || prefs.getBoolean(DebugSettings.PREF_SHOW_DEBUG_SETTINGS, Defaults.PREF_SHOW_DEBUG_SETTINGS))
                SettingsWithoutKey.DEBUG_SETTINGS else null,
            R.string.fine_tune_advanced_title,

            Settings.PREF_PHYSICAL_KEYBOARD_LAYOUT,
            Settings.PREF_PHYSICAL_KEY_LONG_PRESS_POPUP,
            Settings.PREF_ENABLE_EMOJI_ALT_PHYSICAL_KEY,
            Settings.PREF_PHYSICAL_KEYBOARD_SUGGESTION_SHORTCUTS,
            Settings.PREF_EMOJI_MAX_SDK,
            Settings.PREF_URL_DETECTION,
        )
    }
    CategorizedSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_advanced),
        settings = items
    )
}

fun createAdvancedScreenSettings(context: Context) = listOf(
    Setting(context, Settings.PREF_ALWAYS_INCOGNITO_MODE,
        R.string.incognito, R.string.prefs_force_incognito_mode_summary)
    {
        SwitchPreference(it, Defaults.PREF_ALWAYS_INCOGNITO_MODE) { KeyboardSwitcher.getInstance().setThemeNeedsReload() }
    },
    Setting(context, Settings.PREF_AUTOMATION_BROADCASTS, R.string.automation_broadcasts, R.string.automation_broadcasts_summary) {
        SwitchPreference(it, Defaults.PREF_AUTOMATION_BROADCASTS)
    },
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
    Setting(context, SettingsWithoutKey.BACKUP_RESTORE, R.string.backup_restore_title) {
        BackupRestorePreference(it)
    },
    Setting(context, SettingsWithoutKey.APP_QUIRKS, R.string.app_quirks_title) {
        Preference(
            name = it.title,
            description = stringResource(R.string.app_quirks_summary),
            onClick = { SettingsDestination.navigateTo(SettingsDestination.AppQuirks) }
        ) { NextScreenIcon() }
    },
    Setting(context, SettingsWithoutKey.BACKGROUND_SERVICES, R.string.background_services_title) {
        Preference(
            name = it.title,
            description = stringResource(R.string.background_services_summary),
            onClick = { SettingsDestination.navigateTo(SettingsDestination.BackgroundServices) }
        ) { NextScreenIcon() }
    },
    Setting(context, SettingsWithoutKey.DEBUG_SETTINGS, R.string.debug_settings_title) {
        Preference(
            name = it.title,
            onClick = { SettingsDestination.navigateTo(SettingsDestination.Debug) }
        ) { NextScreenIcon() }
    },
    Setting(context, Settings.PREF_EMOJI_MAX_SDK, R.string.prefs_key_emoji_max_sdk) { setting ->
        val ctx = LocalContext.current
        SliderPreference(
            name = setting.title,
            key = setting.key,
            default = 0,
            range = 21f..35f,
            description = {
                "Android " + when(it) {
                    21 -> "5.0"
                    22 -> "5.1"
                    23 -> "6"
                    24 -> "7.0"
                    25 -> "7.1"
                    26 -> "8.0"
                    27 -> "8.1"
                    28 -> "9"
                    29 -> "10"
                    30 -> "11"
                    31 -> "12"
                    32 -> "12L"
                    33 -> "13"
                    34 -> "14"
                    35 -> "15"
                    else -> "version unknown"
                }
            },
            onConfirmed = {
                SupportedEmojis.load(ctx)
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
            }
        )
    },
    Setting(context, Settings.PREF_URL_DETECTION, R.string.url_detection_title, R.string.url_detection_summary) {
        SwitchPreference(it, Defaults.PREF_URL_DETECTION)
    },
)

@Preview
@Composable
private fun Preview() {
    SettingsActivity.settingsContainer = SettingsContainer(LocalContext.current)
    Theme(previewDark) {
        Surface {
            AdvancedSettingsScreen { }
        }
    }
}
