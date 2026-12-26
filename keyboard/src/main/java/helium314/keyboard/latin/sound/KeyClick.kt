// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.sound

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import androidx.annotation.StringRes
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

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

    /** Waking up can be heard with the first key, so it only rests when a keyboard was left open and forgotten. */
    private const val REST_AFTER_MS = 180_000L
    /** A click later than this belongs to no key any more. */
    private const val TOO_LATE_MS = 200L
    /** While sound moves between speaker, headphones and microphone, Android may refuse to open for a moment. */
    private val TRY_AGAIN_MS = longArrayOf(60, 150, 400, 1000)
    private const val TAG = "KeyClick"

    private enum class State { CLOSED, RESTING, RUNNING }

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
    /** When the finger came down that is being handled right now, 0 when a sound has another reason. Main thread. */
    @JvmField var touchedAt = 0L
    private var presses = 0
    @Volatile private var quiet = false
    @Volatile private var broken = false
    /** What should be playing, null while the keyboard is closed. Only used by the worker, as is [openedStyle]. */
    private var wanted: Style? = null
    private var openedStyle: Style? = null

    /** Gets the sound going, called when the keyboard opens and when a setting changes. Does nothing if it already goes. */
    fun prepare(context: Context, style: Style, inHeadphones: Boolean) {
        val appContext = context.applicationContext
        lastPress = SystemClock.uptimeMillis()
        worker.execute {
            quiet = !inHeadphones && headphonesConnected(appContext)
            wanted = if (quiet) null else style
            if (quiet) shut() else run()
        }
    }

    /**
     * Plays the sound of a key, [x] is where it is from left (0) to right (1). A key always sounds the same.
     * @return false only if this phone can't play our sounds at all. When Android refuses for a moment that is no reason
     * to use its own click instead: it sounds different, and skips keys in fast typing.
     */
    fun press(context: Context, style: Style, kind: Int, volume: Float, x: Float, inHeadphones: Boolean): Boolean {
        if (broken) return false
        if (quiet) return true
        val now = SystemClock.uptimeMillis()
        lastPress = now
        val pan = (x.coerceIn(0f, 1f) - 0.5f) * 0.5f
        val left = volume * (1f - pan.coerceAtLeast(0f))
        val right = volume * (1f + pan.coerceAtMost(0f))
        val touched = touchedAt
        presses++
        if (state == State.RUNNING && send(kind, left, right, touched)) return true
        prepare(context, style, inHeadphones)
        worker.execute { play(kind, left, right, now, touched) }
        return true
    }

    private fun play(kind: Int, left: Float, right: Float, pressedAt: Long, touched: Long) {
        if (wanted == null || SystemClock.uptimeMillis() - pressedAt > TOO_LATE_MS) return
        if (state == State.RUNNING && send(kind, left, right, touched)) return
        worker.schedule({ play(kind, left, right, pressedAt, touched) }, 5, TimeUnit.MILLISECONDS)
    }

    /** Keys come from the touch and, when the sound was asleep, from the worker. Two at once would overwrite each other. */
    private fun send(kind: Int, left: Float, right: Float, touched: Long) =
        synchronized(this) { press(kind, left, right, touched) }

    /** Nothing plays or waits while the keyboard is closed. */
    fun close() {
        worker.execute {
            wanted = null
            shut()
            compareWays()
        }
    }

    /** How long sound takes to the speaker as a system, game and media sound, found out once while nothing plays. */
    private var ways: String? = null

    private fun compareWays() {
        if (ways != null || presses < 20 || broken || quiet) return
        ways = WAYS.map { (name, usage) ->
            if (wanted != null) return // the keyboard is back, which comes first
            val took = measure(usage)
            name + if (took < 0) " unknown" else " ${took / 1000} ms"
        }.joinToString()
    }

    /** What the sound really does on this phone, for "Copy report". */
    fun summary(context: Context): String {
        if (presses == 0) return "not played yet"
        if (quiet) return "silent, headphones or a Bluetooth speaker are connected"
        if (broken) return "this phone can't play them"
        val device = try {
            val id = device()
            context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.id == id }?.type
        } catch (e: Exception) { null }
        val output = when (device) {
            null -> "output unknown"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "phone speaker"
            in HEADPHONES -> "headphones or Bluetooth"
            else -> "output type $device"
        }
        return "$output, ${facts()}${ways?.let { ". Ways: $it" } ?: ""}"
    }

    private fun run(attempt: Int = 0) {
        val style = wanted ?: return
        if (broken) return
        if (!libraryLoaded) {
            broken = true
            return
        }
        if (openedStyle == style && isAlive()) {
            if (state == State.RUNNING) return
            if (state == State.RESTING && start()) return running()
        }
        state = State.CLOSED
        // the fast way first, else the ordinary one, which has the same sound
        if (open(style.ordinal, true) && start() || open(style.ordinal, false) && start()) {
            openedStyle = style
            return running()
        }
        Log.w(TAG, "could not open the key sounds, attempt $attempt")
        shut()
        if (attempt < TRY_AGAIN_MS.size) {
            worker.schedule({ if (state == State.CLOSED) run(attempt + 1) }, TRY_AGAIN_MS[attempt], TimeUnit.MILLISECONDS)
        }
    }

    private fun running() {
        state = State.RUNNING
        restLater(REST_AFTER_MS)
    }

    private var rest: ScheduledFuture<*>? = null

    private fun restLater(inMs: Long) {
        rest?.cancel(false)
        rest = worker.schedule({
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
        state = State.CLOSED
        openedStyle = null
        rest?.cancel(false)
        if (!broken && libraryLoaded) nativeClose()
    }

    /** As in AAudio.h */
    private val WAYS = mapOf("system" to 13, "game" to 14, "media" to 1)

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

    private external fun open(style: Int, fast: Boolean): Boolean
    private external fun isAlive(): Boolean
    private external fun start(): Boolean
    private external fun pause()
    private external fun nativeClose()
    private external fun press(kind: Int, left: Float, right: Float, touchedMs: Long): Boolean
    private external fun facts(): String
    private external fun device(): Int
    private external fun measure(usage: Int): Int
}
