// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.sound

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import androidx.annotation.StringRes
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * The keyboard's own key sounds (keyclick.cpp). They are ready before the first key and play with the touch, where
 * Android's own click has to travel through the system first and is heard late.
 * The sound runs only while someone types: it rests after [REST_AFTER_MS] without a key, and closes with the keyboard.
 */
object KeyClick {
    /** In the order of keyclick_sounds.h */
    enum class Style(val key: String, @StringRes val title: Int) {
        WOOD("wood", R.string.key_sound_wood),
        BLOCK("block", R.string.key_sound_block),
        KEY("key", R.string.key_sound_key),
        MARIMBA("marimba", R.string.key_sound_marimba),
        DROP("drop", R.string.key_sound_drop),
        POP("pop", R.string.key_sound_pop),
        SOFT("soft", R.string.key_sound_soft),
        DEEP("deep", R.string.key_sound_deep),
    }

    // kinds of keys, as in keyclick_sounds.h
    const val LETTER = 0
    const val SPACE = 1
    const val DELETE = 2
    const val ENTER = 3

    private const val VARIANTS = 4
    private const val REST_AFTER_MS = 20_000L
    private const val TAG = "KeyClick"

    private enum class State { CLOSED, RESTING, RUNNING, BROKEN }

    // opening and starting takes a moment, so it never happens on the thread that handles touches
    private val worker = ScheduledThreadPoolExecutor(1) { Thread(it, "KeyClick").apply { priority = Thread.MAX_PRIORITY } }.apply {
        setKeepAliveTime(5, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private val libraryLoaded by lazy {
        try {
            System.loadLibrary("keyclick")
            true
        } catch (e: Throwable) {
            Log.e(TAG, "no key sounds of our own", e)
            false
        }
    }

    @Volatile private var state = State.CLOSED
    @Volatile private var lastPress = 0L
    @Volatile private var quiet = false
    private var openedStyle: Style? = null // only used by the worker
    private var lastVariant = 0

    /** Gets the sound going, called when the keyboard opens and when the style changes. */
    fun prepare(context: Context, style: Style, inHeadphones: Boolean) {
        val appContext = context.applicationContext
        lastPress = SystemClock.uptimeMillis()
        worker.execute {
            quiet = !inHeadphones && headphonesConnected(appContext)
            if (quiet) shut() else run(style)
        }
    }

    /**
     * Plays the sound of a key, [x] is where it is from left (0) to right (1).
     * @return false if this phone can't play our sounds, so another one is needed
     */
    fun press(context: Context, style: Style, kind: Int, volume: Float, x: Float, inHeadphones: Boolean): Boolean {
        if (state == State.BROKEN) return false
        if (quiet) return true
        lastPress = SystemClock.uptimeMillis()
        lastVariant = (lastVariant + 1 + Random.nextInt(VARIANTS - 1)) % VARIANTS // never the same one twice
        val variant = lastVariant
        val pan = (x.coerceIn(0f, 1f) - 0.5f) * 0.5f
        val left = volume * (1f - pan.coerceAtLeast(0f))
        val right = volume * (1f + pan.coerceAtMost(0f))
        if (state == State.RUNNING && press(kind, variant, left, right)) return true
        prepare(context, style, inHeadphones)
        worker.execute { if (state == State.RUNNING) press(kind, variant, left, right) }
        return true
    }

    /** Nothing plays or waits while the keyboard is closed. */
    fun close() {
        if (state != State.CLOSED) worker.execute { shut() }
    }

    private fun run(style: Style) {
        if (state == State.BROKEN) return
        if (!libraryLoaded) {
            state = State.BROKEN
            return
        }
        if (state == State.CLOSED || openedStyle != style || !start()) {
            if (!open(style.ordinal) || !start()) {
                Log.w(TAG, "could not open the key sounds")
                shut()
                state = State.BROKEN
                return
            }
            openedStyle = style
        }
        val wasRunning = state == State.RUNNING
        state = State.RUNNING
        if (!wasRunning) restLater(REST_AFTER_MS)
    }

    private fun restLater(inMs: Long) {
        worker.schedule({
            if (state == State.RUNNING) {
                val left = lastPress + REST_AFTER_MS - SystemClock.uptimeMillis()
                if (left > 0) restLater(left)
                else {
                    state = State.RESTING
                    pause()
                }
            }
        }, inMs, TimeUnit.MILLISECONDS)
    }

    private fun shut() {
        if (state == State.CLOSED || !libraryLoaded) return
        state = State.CLOSED
        nativeClose()
    }

    fun headphonesConnected(context: Context): Boolean = try {
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }
    } catch (e: Exception) {
        false
    }

    private val HEADPHONES = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
    )

    private external fun open(style: Int): Boolean
    private external fun start(): Boolean
    private external fun pause()
    private external fun nativeClose()
    private external fun press(kind: Int, variant: Int, left: Float, right: Float): Boolean
}
