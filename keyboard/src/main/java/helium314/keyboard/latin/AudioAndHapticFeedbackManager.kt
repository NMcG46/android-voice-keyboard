/*
 * Copyright (C) 2012 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.sound.KeyClick
import kotlin.math.max
import kotlin.math.min

/**
 * This class gathers audio feedback and haptic feedback functions.
 *
 * It offers a consistent and simple interface that allows LatinIME to forget about the
 * complexity of settings and the like.
 */
class AudioAndHapticFeedbackManager private constructor() {
    private var mContext: Context? = null
    private var mAudioManager: AudioManager? = null
    private var mVibrator: Vibrator? = null
    private val mSupportedPrimitives = mutableMapOf<Int, Boolean>()
    private var mLastGestureVibrationTime = 0L

    private var mSettingsValues: SettingsValues? = null
    private var mSoundOn = false
    private var mDoNotDisturb = false
    private var mInputViewShown = false
    private val mPops = mutableMapOf<Int, VibrationEffect?>()

    private fun initInternal(context: Context) {
        mContext = context.applicationContext
        mAudioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        mVibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun performHapticAndAudioFeedback(
        code: Int,
        viewToPerformHapticFeedbackOn: View?,
        hapticEvent: HapticEvent
    ) {
        performAudioFeedback(code, hapticEvent)
        performHapticFeedback(viewToPerformHapticFeedbackOn, hapticEvent)
    }

    fun hasVibrator(): Boolean = mVibrator?.hasVibrator() == true

    fun hasAmplitudeControl(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mVibrator?.hasAmplitudeControl() == true

    fun vibrate(milliseconds: Long) {
        vibrate(milliseconds, -1)
    }

    fun vibrate(milliseconds: Long, amplitudePercent: Int) {
        val vibrator = mVibrator ?: return
        if (milliseconds <= 0) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val safeAmplitude = if (amplitudePercent < 0) {
                    VibrationEffect.DEFAULT_AMPLITUDE
                } else {
                    (amplitudePercent * 255 / 100).coerceIn(1, 255)
                }
                val effect = VibrationEffect.createOneShot(milliseconds, safeAmplitude)
                vibrateWithAttributes(vibrator, effect)
            } else {
                vibrator.vibrate(milliseconds)
            }
        } catch (_: Throwable) {
        }
    }

    private fun reevaluateIfSoundIsOn(): Boolean {
        val settings = mSettingsValues ?: return false
        val audioManager = mAudioManager ?: return false
        if (!settings.mSoundOn) return false
        if (settings.mSoundMuteInDnd && mDoNotDisturb) return false
        if (settings.mSoundMuteInSilent && audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        return true
    }

    @JvmOverloads
    fun performAudioFeedback(code: Int, hapticEvent: HapticEvent, keyXRatio: Float = 0.5f) {
        if (!mSoundOn || hapticEvent != HapticEvent.KEY_PRESS) return

        val settings = mSettingsValues ?: return
        val volume = loudness(settings.mKeypressSoundVolume)
        val style = keyClickStyle()
        if (style != null && settings.mKeypressSoundWay != KeyClick.Way.ANDROID) {
            val kind = when (code) {
                KeyCode.DELETE, KeyCode.DELETE_WORD, KeyCode.FORWARD_DELETE, KeyCode.FORWARD_DELETE_WORD -> KeyClick.DELETE
                Constants.CODE_ENTER -> KeyClick.ENTER
                Constants.CODE_SPACE -> KeyClick.SPACE
                else -> KeyClick.LETTER
            }
            if (KeyClick.press(mContext ?: return, style, kind, volume, keyXRatio, settings.mSoundPlayOverBluetooth, settings.mKeypressSoundWay)) return
        }

        val audioManager = mAudioManager ?: return
        val sound = when (code) {
            KeyCode.DELETE -> AudioManager.FX_KEYPRESS_DELETE
            Constants.CODE_ENTER -> AudioManager.FX_KEYPRESS_RETURN
            Constants.CODE_SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
            else -> AudioManager.FX_KEYPRESS_STANDARD
        }
        audioManager.playSoundEffect(sound, volume)
    }

    fun performHapticFeedback(viewToPerformHapticFeedbackOn: View?, hapticEvent: HapticEvent) {
        val settings = mSettingsValues ?: return
        if (!settings.mVibrateOn || (mDoNotDisturb && !settings.mVibrateInDndMode)) return
        if (hapticEvent == HapticEvent.NO_HAPTICS) return

        // Silence vibration if user explicitly configured 0% amplitude
        if (settings.mKeypressVibrationAmplitude == 0) return

        val vibrator = mVibrator
        val isGesture = hapticEvent == HapticEvent.GESTURE_MOVE

        // Pacing check for gesture scrub events to prevent overlapping motor commands and chatter
        if (isGesture) {
            val now = SystemClock.uptimeMillis()
            if (now - mLastGestureVibrationTime < MIN_GESTURE_HAPTIC_INTERVAL_MS) {
                return
            }
            mLastGestureVibrationTime = now
        }

        val feedbackConstant = if (isGesture) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                HapticFeedbackConstants.SEGMENT_TICK
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                HapticFeedbackConstants.TEXT_HANDLE_MOVE
            } else {
                HapticFeedbackConstants.KEYBOARD_TAP
            }
        } else {
            hapticEvent.feedbackConstant
        }

        val hapticEngine = settings.mHapticEngine
        if (hapticEngine == Settings.HAPTIC_ENGINE_POP && !isGesture && vibrator != null) {
            pop(vibrator, settings.mKeypressVibrationAmplitude, hapticEvent)?.let {
                vibrateWithAttributes(vibrator, it)
                return
            }
        }
        val allowDuration = hapticEvent.allowCustomDuration || isGesture
        val hasCustomDuration = settings.mKeypressVibrationDuration >= 0
        val hasCustomAmplitude = settings.mKeypressVibrationAmplitude >= 0

        // 1. One-shot engine override: If user selected legacy one-shot, use timed pulse directly
        if (hapticEngine == Settings.HAPTIC_ENGINE_ONESHOT) {
            val duration = if (isGesture) {
                if (hasCustomDuration) settings.mKeypressVibrationDuration.toLong().coerceAtMost(6L) else 5L
            } else {
                if (hasCustomDuration) settings.mKeypressVibrationDuration.toLong() else 15L
            }
            val amplitude = if (isGesture && settings.mKeypressVibrationAmplitude > 0) {
                (settings.mKeypressVibrationAmplitude * 0.4f).toInt().coerceIn(1, 255)
            } else {
                settings.mKeypressVibrationAmplitude
            }
            vibrate(duration, amplitude)
            return
        }

        // 2. Native system view haptics: when engine is "system" (default) and duration/amplitude are default,
        // prioritize view.performHapticFeedback to trigger the hardware-tuned waveform (e.g. Pixel KEYBOARD_TAP).
        if (hapticEngine == Settings.HAPTIC_ENGINE_SYSTEM && !hasCustomDuration && !hasCustomAmplitude) {
            val performed = try {
                viewToPerformHapticFeedbackOn?.performHapticFeedback(
                    feedbackConstant,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                ) == true
            } catch (_: Throwable) {
                false
            }
            if (performed) return
        }

        // 3. Custom duration override: If user explicitly configured duration (ms), use one-shot.
        // Gestures respect custom settings, clamped to 6ms and softened amplitude to avoid rumbling while scrubbing.
        if (allowDuration && hasCustomDuration) {
            val duration = if (isGesture) {
                settings.mKeypressVibrationDuration.toLong().coerceAtMost(6L)
            } else {
                settings.mKeypressVibrationDuration.toLong()
            }
            val amplitude = if (isGesture && settings.mKeypressVibrationAmplitude > 0) {
                (settings.mKeypressVibrationAmplitude * 0.4f).toInt().coerceIn(1, 255)
            } else {
                settings.mKeypressVibrationAmplitude
            }
            vibrate(duration, amplitude)
            return
        }

        // 3. Modern Primitive Haptics (API 30+) with amplitude scaling
        if (vibrator != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val primitiveId = when (hapticEvent) {
                HapticEvent.KEY_LONG_PRESS -> VibrationEffect.Composition.PRIMITIVE_CLICK
                HapticEvent.GESTURE_MOVE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isPrimitiveSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_LOW_TICK)) {
                        VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                    } else {
                        VibrationEffect.Composition.PRIMITIVE_TICK
                    }
                }
                else -> VibrationEffect.Composition.PRIMITIVE_TICK
            }

            val isSupported = isPrimitiveSupported(vibrator, primitiveId)

            if (isSupported) {
                try {
                    val baseScale = if (hasCustomAmplitude && settings.mKeypressVibrationAmplitude > 0) {
                        (settings.mKeypressVibrationAmplitude / 100f).coerceIn(0.01f, 1.0f)
                    } else {
                        1.0f
                    }
                    val userScale = if (isGesture) {
                        if (primitiveId == VibrationEffect.Composition.PRIMITIVE_TICK) {
                            (baseScale * 0.35f).coerceIn(0.01f, 1.0f)
                        } else {
                            (baseScale * 0.5f).coerceIn(0.01f, 1.0f)
                        }
                    } else {
                        baseScale
                    }

                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(primitiveId, userScale)
                        .compose()

                    vibrateWithAttributes(vibrator, effect)
                    return
                } catch (_: Throwable) {
                    // Fall through to predefined effects if composition fails on OEM driver
                }
            }
        }

        // 4. Predefined hardware effects (API 29+)
        if (vibrator != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val effectId = when (hapticEvent) {
                HapticEvent.KEY_LONG_PRESS -> VibrationEffect.EFFECT_HEAVY_CLICK
                else -> VibrationEffect.EFFECT_TICK
            }
            try {
                val effect = VibrationEffect.createPredefined(effectId)
                vibrateWithAttributes(vibrator, effect)
                return
            } catch (_: Throwable) {
                // Fall through to system view haptics if effect is unsupported
            }
        }

        // 5. Default system view fallback (Legacy API < 29 or total HAL fallback)
        try {
            viewToPerformHapticFeedbackOn?.performHapticFeedback(
                feedbackConstant,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
            )
        } catch (_: Throwable) {
        }
    }

    /**
     * A short, crisp knock that goes with the key sound. [strength] is in percent, or negative for the usual one.
     * The effects are kept: building one for every key would make it late.
     */
    private fun pop(vibrator: Vibrator, strength: Int, event: HapticEvent): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val percent = (if (strength < 0) DEFAULT_POP_STRENGTH else strength).coerceIn(1, 100)
        val long = event == HapticEvent.KEY_LONG_PRESS
        return mPops.getOrPut(if (long) -percent else percent) {
            try {
                val scale = percent / 100f
                if (isPrimitiveSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_CLICK))
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, if (long) (scale * 1.4f).coerceAtMost(1f) else scale)
                        .compose()
                else VibrationEffect.createPredefined(when {
                    long -> VibrationEffect.EFFECT_HEAVY_CLICK
                    percent < 35 -> VibrationEffect.EFFECT_TICK
                    else -> VibrationEffect.EFFECT_CLICK
                })
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun isPrimitiveSupported(vibrator: Vibrator, primitiveId: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return mSupportedPrimitives.getOrPut(primitiveId) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    vibrator.areAllPrimitivesSupported(primitiveId)
                } else {
                    vibrator.arePrimitivesSupported(primitiveId).firstOrNull() == true
                }
            } catch (_: Throwable) {
                false
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun vibrateWithAttributes(vibrator: Vibrator, effect: VibrationEffect) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attributes = android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_TOUCH)
                vibrator.vibrate(effect, attributes)
            } else {
                val attributes = android.media.AudioAttributes.Builder()
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .build()
                vibrator.vibrate(effect, attributes)
            }
        } catch (_: Throwable) {
            try {
                vibrator.vibrate(effect)
            } catch (_: Throwable) {
            }
        }
    }

    fun onSettingsChanged(settingsValues: SettingsValues?) {
        mSettingsValues = settingsValues
        mSoundOn = reevaluateIfSoundIsOn()
        if (mInputViewShown) prepareSound()
    }

    /** Gets the sound ready with the settings as they are now, for a page where keys are tried. */
    fun prepareToTry() {
        val settings = Settings.getInstance()
        settings.loadSettings(mContext ?: return)
        onSettingsChanged(Settings.getValues())
        prepareSound()
    }

    /** One key press with the settings as they are now, for someone who is just changing them. */
    fun tryOut(view: View?) {
        val settings = Settings.getInstance()
        settings.loadSettings(mContext ?: return)
        onSettingsChanged(Settings.getValues())
        performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
    }

    fun doneTrying() {
        if (!mInputViewShown) KeyClick.close()
    }

    fun onRingerModeChanged(doNotDisturb: Boolean) {
        mDoNotDisturb = doNotDisturb
        mSoundOn = reevaluateIfSoundIsOn()
    }

    /** The chosen sound of our own, or null for Android's click. */
    private fun keyClickStyle() = KeyClick.Style.entries.firstOrNull { it.key == mSettingsValues?.mKeypressSoundStyle }

    private fun prepareSound() {
        val context = mContext ?: return
        val style = keyClickStyle()
        val way = mSettingsValues?.mKeypressSoundWay ?: KeyClick.Way.SYSTEM
        if (mSoundOn && style != null && way != KeyClick.Way.ANDROID)
            KeyClick.prepare(context, style, mSettingsValues?.mSoundPlayOverBluetooth == true, way)
        else KeyClick.close()
    }

    fun onStartInputView() {
        mInputViewShown = true
        prepareSound()
    }

    fun onFinishInputView() {
        mInputViewShown = false
        KeyClick.close()
    }

    fun onDestroy() {
        mSupportedPrimitives.clear()
        mPops.clear()
        mInputViewShown = false
        KeyClick.close()
    }

    companion object {
        private const val DEFAULT_POP_STRENGTH = 55

        /** Ears hear steps, not amounts: this way the low end of the slider is really quiet. */
        fun loudness(slider: Float): Float {
            val value = (if (slider < 0) Defaults.PREF_KEYPRESS_SOUND_VOLUME else slider).coerceIn(0f, 1f)
            return value * value
        }

        private const val MIN_GESTURE_HAPTIC_INTERVAL_MS = 40L
        @SuppressLint("StaticFieldLeak") // holds the application context
        private val sInstance = AudioAndHapticFeedbackManager()

        fun getInstance(): AudioAndHapticFeedbackManager = sInstance

        fun init(context: Context) {
            sInstance.initInternal(context)
        }
    }
}
