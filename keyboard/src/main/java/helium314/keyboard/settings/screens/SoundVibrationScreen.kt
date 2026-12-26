// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings.Global
import android.provider.Settings.System
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.sound.KeyClick
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.Card
import helium314.keyboard.settings.NextScreenIcon
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SliderPreference
import helium314.keyboard.settings.preferences.SwitchPreference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

@Composable
fun SoundVibrationScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val changes = ((ctx.getActivity() as? SettingsActivity)?.prefChanged ?: MutableStateFlow(0)).collectAsState()
    // the keyboard itself may not have run yet
    val manager = remember { AudioAndHapticFeedbackManager.init(ctx); AudioAndHapticFeedbackManager.getInstance() }
    DisposableEffect(Unit) { onDispose { manager.doneTrying() } }
    val items = remember(changes.value) {
        val sound = prefs.getBoolean(Settings.PREF_SOUND_ON, Defaults.PREF_SOUND_ON)
        val vibration = manager.hasVibrator() && prefs.getBoolean(Settings.PREF_VIBRATE_ON, Defaults.PREF_VIBRATE_ON)
        val buzz = prefs.getString(Settings.PREF_HAPTIC_ENGINE, Defaults.PREF_HAPTIC_ENGINE) == Settings.HAPTIC_ENGINE_ONESHOT
        listOf(
            R.string.menu_sound,
            Settings.PREF_SOUND_ON,
            if (sound) SettingsWithoutKey.CLICK_SPEED else null,
            if (sound) Settings.PREF_KEYPRESS_SOUND_STYLE else null,
            if (sound) Settings.PREF_KEYPRESS_SOUND_VOLUME else null,
            if (sound) Settings.PREF_SOUND_PLAY_OVER_BLUETOOTH else null,
            R.string.menu_vibration,
            if (manager.hasVibrator()) Settings.PREF_VIBRATE_ON else null,
            if (vibration) Settings.PREF_HAPTIC_ENGINE else null,
            if (vibration && buzz) Settings.PREF_VIBRATION_DURATION_SETTINGS else null,
            if (vibration) Settings.PREF_VIBRATION_AMPLITUDE_SETTINGS else null,
            if (vibration) Settings.PREF_VIBRATE_IN_DND_MODE else null,
        )
    }
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_sound_vibration),
        settings = items,
        headerContent = { PhoneHints(changes.value) },
    )
}

/** Something on the phone that decides whether keys are heard and felt, and the way to change it. */
internal class PhoneHint(val title: String, val summary: String?, val open: ((Context) -> Unit)?)

/** What keeps keys from being heard or felt although it is on here. Empty when nothing does. */
internal fun phoneHints(ctx: Context): List<PhoneHint> {
    val prefs = ctx.prefs()
    val audio = ctx.getSystemService(AudioManager::class.java)
    val samsung = Build.MANUFACTURER.equals("samsung", true)
    fun hint(title: Int, summary: Int, open: (Context) -> Unit) = PhoneHint(ctx.getString(title), ctx.getString(summary), open)
    val dnd = Global.getInt(ctx.contentResolver, "zen_mode", 0) != 0
    return buildList {
        if (prefs.getBoolean(Settings.PREF_SOUND_ON, Defaults.PREF_SOUND_ON)) {
            if (dnd) add(hint(R.string.hint_dnd, R.string.hint_dnd_summary) { it.openPhone("android.settings.ZEN_MODE_SETTINGS") })
            else if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL)
                add(hint(R.string.hint_silent, R.string.hint_silent_summary) { it.openPhone(android.provider.Settings.ACTION_SOUND_SETTINGS) })
            else if (audio.getStreamVolume(AudioManager.STREAM_SYSTEM) == 0)
                add(PhoneHint(ctx.getString(R.string.hint_volume_zero, SYSTEM_VOLUME), ctx.getString(R.string.hint_volume_zero_summary), ::showVolume))
            if (!prefs.getBoolean(Settings.PREF_SOUND_PLAY_OVER_BLUETOOTH, Defaults.PREF_SOUND_PLAY_OVER_BLUETOOTH)
                && KeyClick.headphonesConnected(ctx))
                add(hint(R.string.hint_headphones, R.string.hint_headphones_summary) {
                    it.prefs().edit { putBoolean(Settings.PREF_SOUND_PLAY_OVER_BLUETOOTH, true) }
                })
        }
        if (!AudioAndHapticFeedbackManager.getInstance().hasVibrator())
            add(PhoneHint(ctx.getString(R.string.hint_no_vibrator), null, null))
        else if (prefs.getBoolean(Settings.PREF_VIBRATE_ON, Defaults.PREF_VIBRATE_ON)) {
            @Suppress("DEPRECATION")
            val off = System.getInt(ctx.contentResolver, System.HAPTIC_FEEDBACK_ENABLED, 1) == 0
                || System.getInt(ctx.contentResolver, "haptic_feedback_intensity", 1) == 0
            if (off) add(hint(R.string.hint_vibration_off,
                if (samsung) R.string.hint_vibration_off_samsung_summary else R.string.hint_vibration_off_summary)
                { it.openPhone(android.provider.Settings.ACTION_SOUND_SETTINGS) })
            else if (ctx.getSystemService(PowerManager::class.java).isPowerSaveMode)
                add(hint(R.string.hint_battery_saver, R.string.hint_battery_saver_summary) {
                    it.openPhone(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS)
                })
        }
    }
}

/** The slider's name on the phone. */
private const val SYSTEM_VOLUME = "System"

private fun Context.openPhone(action: String) {
    try {
        startActivity(Intent(action))
    } catch (e: Exception) {
        Log.w("SoundVibration", "no page for $action", e)
        startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
    }
}

/** Shows the phone's own slider for the volume that key sounds follow. */
private fun showVolume(ctx: Context) {
    try {
        ctx.getSystemService(AudioManager::class.java)
            .adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
    } catch (e: SecurityException) { // Do Not Disturb doesn't allow it
        ctx.openPhone(android.provider.Settings.ACTION_SOUND_SETTINGS)
    }
}

@Composable
private fun PhoneHints(changes: Int) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val audio = remember { ctx.getSystemService(AudioManager::class.java) }
    fun volume() = audio.getStreamVolume(AudioManager.STREAM_SYSTEM) * 100 / audio.getStreamMaxVolume(AudioManager.STREAM_SYSTEM).coerceAtLeast(1)
    var hints by remember { mutableStateOf(phoneHints(ctx)) }
    var volume by remember { mutableStateOf(volume()) }
    // read again while the page is open, so a hint goes away as soon as it is taken care of
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(changes, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                hints = phoneHints(ctx)
                volume = volume()
                delay(1000)
            }
        }
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column {
            hints.forEach { hint ->
                Preference(
                    name = hint.title,
                    description = hint.summary,
                    enabled = hint.open != null,
                    onClick = { hint.open?.invoke(ctx) },
                    icon = R.drawable.ic_settings_about,
                ) { if (hint.open != null) NextScreenIcon() }
            }
            if (hints.isEmpty() && ctx.prefs().getBoolean(Settings.PREF_SOUND_ON, Defaults.PREF_SOUND_ON)) Preference(
                name = stringResource(R.string.hint_all_good),
                description = stringResource(R.string.hint_all_good_summary, SYSTEM_VOLUME, volume),
                onClick = { showVolume(ctx) },
                icon = R.drawable.ic_check_circle_filled,
            )
            Preference(
                name = stringResource(R.string.key_feedback_try),
                description = stringResource(R.string.key_feedback_try_summary),
                onClick = { AudioAndHapticFeedbackManager.getInstance().tryOut(view) },
                icon = R.drawable.ic_keyboard_sound,
            )
        }
    }
}

private fun tryOut() = AudioAndHapticFeedbackManager.getInstance().tryOut(null)

fun createSoundVibrationSettings(context: Context) = listOf(
    Setting(context, Settings.PREF_SOUND_ON, R.string.sound_on_keypress) {
        SwitchPreference(it, Defaults.PREF_SOUND_ON) { tryOut() }
    },
    Setting(context, SettingsWithoutKey.CLICK_SPEED, R.string.click_speed, R.string.click_speed_summary) {
        Preference(
            name = it.title,
            description = it.description,
            onClick = { SettingsDestination.navigateTo(SettingsDestination.ClickSpeed) },
            icon = R.drawable.ic_keyboard_sound,
        ) { NextScreenIcon() }
    },
    Setting(context, Settings.PREF_KEYPRESS_SOUND_STYLE, R.string.prefs_keypress_sound_style_settings) {
        val items = KeyClick.Style.entries.map { style -> stringResource(style.title) to style.key } +
            (stringResource(R.string.prefs_keypress_sound_style_system) to "system")
        ListPreference(it, items, Defaults.PREF_KEYPRESS_SOUND_STYLE) { tryOut() }
    },
    Setting(context, Settings.PREF_KEYPRESS_SOUND_VOLUME, R.string.prefs_keypress_sound_volume_settings) { setting ->
        SliderPreference(
            name = setting.title,
            key = setting.key,
            default = Defaults.PREF_KEYPRESS_SOUND_VOLUME,
            description = { "${(it * 100).roundToInt()}%" },
            range = 0.04f..1f,
            onConfirmed = { tryOut() }
        )
    },
    Setting(context, Settings.PREF_SOUND_PLAY_OVER_BLUETOOTH, R.string.prefs_sound_play_over_bluetooth, R.string.prefs_sound_play_over_bluetooth_summary) {
        SwitchPreference(it, Defaults.PREF_SOUND_PLAY_OVER_BLUETOOTH)
    },
    Setting(context, Settings.PREF_VIBRATE_ON, R.string.vibrate_on_keypress) {
        SwitchPreference(it, Defaults.PREF_VIBRATE_ON) { tryOut() }
    },
    Setting(context, Settings.PREF_HAPTIC_ENGINE, R.string.prefs_haptic_engine) { setting ->
        val items = listOf(
            stringResource(R.string.haptic_engine_pop) to Settings.HAPTIC_ENGINE_POP,
            stringResource(R.string.haptic_engine_primitives) to Settings.HAPTIC_ENGINE_PRIMITIVES,
            stringResource(R.string.haptic_engine_system) to Settings.HAPTIC_ENGINE_SYSTEM,
            stringResource(R.string.haptic_engine_oneshot) to Settings.HAPTIC_ENGINE_ONESHOT,
        )
        ListPreference(setting, items, Defaults.PREF_HAPTIC_ENGINE) { tryOut() }
    },
    Setting(context, Settings.PREF_VIBRATION_DURATION_SETTINGS, R.string.prefs_keypress_vibration_duration_settings) { setting ->
        SliderPreference(
            name = setting.title,
            key = setting.key,
            default = Defaults.PREF_VIBRATION_DURATION_SETTINGS,
            description = {
                if (it < 0) stringResource(R.string.settings_system_default)
                else stringResource(R.string.abbreviation_unit_milliseconds, it.toString())
            },
            range = -1f..100f,
            onValueChanged = { it?.let { AudioAndHapticFeedbackManager.getInstance().vibrate(it.toLong()) } }
        )
    },
    Setting(context, Settings.PREF_VIBRATION_AMPLITUDE_SETTINGS, R.string.prefs_keypress_vibration_amplitude_settings) { setting ->
        SliderPreference(
            name = setting.title,
            key = setting.key,
            default = Defaults.PREF_VIBRATION_AMPLITUDE_SETTINGS,
            description = {
                if (it < 0) stringResource(R.string.settings_system_default)
                else "$it%"
            },
            range = -1f..100f,
            onConfirmed = { tryOut() }
        )
    },
    Setting(context, Settings.PREF_VIBRATE_IN_DND_MODE, R.string.vibrate_in_dnd_mode) {
        SwitchPreference(it, Defaults.PREF_VIBRATE_IN_DND_MODE)
    },
)
