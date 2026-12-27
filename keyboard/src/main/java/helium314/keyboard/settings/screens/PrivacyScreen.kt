/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.settings.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.settings.NextScreenIcon
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.preferences.BackupRestorePreference
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SwitchPreference

@Composable
fun PrivacyScreen(onClickBack: () -> Unit) {
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_privacy),
        settings = listOf(
            Settings.PREF_ALWAYS_INCOGNITO_MODE,
            SettingsWithoutKey.APP_QUIRKS,
            Settings.PREF_AUTOMATION_BROADCASTS,
            SettingsWithoutKey.BACKGROUND_SERVICES,
            SettingsWithoutKey.BACKUP_RESTORE,
        )
    )
}

fun createPrivacySettings(context: Context) = listOf(
    Setting(context, Settings.PREF_ALWAYS_INCOGNITO_MODE,
        R.string.incognito, R.string.prefs_force_incognito_mode_summary)
    {
        SwitchPreference(it, Defaults.PREF_ALWAYS_INCOGNITO_MODE) { KeyboardSwitcher.getInstance().setThemeNeedsReload() }
    },
    Setting(context, SettingsWithoutKey.APP_QUIRKS, R.string.app_quirks_title) {
        Preference(
            name = it.title,
            description = stringResource(R.string.app_quirks_summary),
            onClick = { SettingsDestination.navigateTo(SettingsDestination.AppQuirks) }
        ) { NextScreenIcon() }
    },
    Setting(context, Settings.PREF_AUTOMATION_BROADCASTS, R.string.automation_broadcasts, R.string.automation_broadcasts_summary) {
        SwitchPreference(it, Defaults.PREF_AUTOMATION_BROADCASTS)
    },
    Setting(context, SettingsWithoutKey.BACKGROUND_SERVICES, R.string.background_services_title) {
        Preference(
            name = it.title,
            description = stringResource(R.string.background_services_summary),
            onClick = { SettingsDestination.navigateTo(SettingsDestination.BackgroundServices) }
        ) { NextScreenIcon() }
    },
    Setting(context, SettingsWithoutKey.BACKUP_RESTORE, R.string.backup_restore_title) {
        BackupRestorePreference(it)
    },
)
