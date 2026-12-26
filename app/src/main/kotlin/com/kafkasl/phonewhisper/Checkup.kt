package com.kafkasl.phonewhisper

import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.view.inputmethod.InputMethodManager
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils

/** Everything that has to be right for the app to work well, each read from the phone when it is shown. */
enum class Checkup(val icon: Look.Icon, val title: String) {
    MICROPHONE(Look.Icon.MIC, "Microphone"),
    BUBBLE(Look.Icon.BUBBLE, "Bubble"),
    SPEECH(Look.Icon.KEY, "Speech service"),
    KEYBOARD(Look.Icon.KEYBOARD, "Keyboard"),
    BATTERY(Look.Icon.BATTERY, "Stays on"),
    UPDATES(Look.Icon.UPDATE, "Updates"),
    SOUND(Look.Icon.SOUND, "Start sound"),
    BACKUP(Look.Icon.PHONE, "On-phone backup");

    /** [good]: true when it works, false when it needs fixing, null when it is only a suggestion. */
    data class Result(val good: Boolean?, val words: String)

    fun look(ctx: Context): Result {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        return when (this) {
            MICROPHONE -> if (SelfCheck.micAllowed(ctx)) Result(true, "Allowed") else Result(false, "Not allowed yet. Tap to fix.")
            BUBBLE -> if (WhisperAccessibilityService.instance != null) Result(true, "On") else Result(false, "Off. Tap to turn it on.")
            SPEECH -> when {
                AppPrefs.isOnPhone(prefs) ->
                    if (PhoneBackup.isReady(ctx)) Result(true, "Your phone writes your words itself") else if (PhoneBackup.downloading) Result(null, PhoneBackup.status) else Result(false, "Your phone needs a download. Tap to get it.")
                AppPrefs.isElevenLabs(prefs) -> Result(true, "Your ElevenLabs key is saved")
                else -> Health.keyProblem.let {
                    when {
                        it == null -> Result(null, "Asking Google about your key...")
                        it.isEmpty() -> Result(true, "Google accepts your key")
                        else -> Result(false, it)
                    }
                }
            }
            KEYBOARD -> when (keyboard(ctx)) {
                Keyboard.OFF -> Result(null, "Off. Tap to turn it on, or keep using yours with the bubble.")
                Keyboard.ON -> Result(null, "On, but another keyboard is in use. Tap to switch.")
                Keyboard.IN_USE -> Result(true, "On and in use")
            }
            BATTERY -> if (ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName))
                Result(true, "Your phone won't put it to sleep") else Result(null, "Your phone may put it to sleep. Tap to stop that.")
            UPDATES -> if (ctx.packageManager.canRequestPackageInstalls()) Result(true, "They install by themselves") else Result(false, "Off. Tap to turn them on.")
            SOUND -> if (DictationPrefs.startSound(prefs) == StartSound.OFF) Result(true, "Turned off in the app") else {
                val audio = ctx.getSystemService(AudioManager::class.java)
                when {
                    audio.ringerMode == AudioManager.RINGER_MODE_SILENT -> Result(true, "Quiet, because your phone is on silent")
                    !StartTone.canPlay(ctx) -> Result(true, "Quiet, because your media volume is at zero")
                    else -> Result(true, "Plays when you start talking")
                }
            }
            BACKUP -> when {
                PhoneBackup.isReady(ctx) -> Result(true, if (AppPrefs.isOnPhone(prefs)) "Works with and without internet" else "Ready for when you're offline")
                PhoneBackup.downloading -> Result(null, PhoneBackup.status)
                else -> Result(null, "Not set up. Tap for dictation without internet.")
            }
        }
    }

    enum class Keyboard { OFF, ON, IN_USE }

    companion object {
        fun keyboard(ctx: Context): Keyboard {
            val all = ctx.getSystemService(InputMethodManager::class.java)
            return when {
                !UncachedInputMethodManagerUtils.isThisImeEnabled(ctx, all) -> Keyboard.OFF
                !UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, all) -> Keyboard.ON
                else -> Keyboard.IN_USE
            }
        }
    }
}
