// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.sound

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import androidx.annotation.StringRes
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/**
 * The keyboard's own key sounds (keyclick.cpp). They are ready before the first key and play with the touch, where
 * Android's own click has to travel through the system first and is heard late.
 * The sound runs only while someone types: it rests after [REST_AFTER_MS] without a key, and closes with the keyboard.
 */
object KeyClick {
    /** [id] is the number in keyclick_sounds.h */
    enum class Style(val key: String, val id: Int, @StringRes val title: Int) {
        CRISP("crisp", 8, R.string.key_sound_crisp),
        KEY("key", 2, R.string.key_sound_key),
        BLOCK("block", 1, R.string.key_sound_block),
        WOOD("wood", 0, R.string.key_sound_wood),
        MARIMBA("marimba", 3, R.string.key_sound_marimba),
        DROP("drop", 4, R.string.key_sound_drop),
        POP("pop", 5, R.string.key_sound_pop),
        SOFT("soft", 6, R.string.key_sound_soft),
        DEEP("deep", 7, R.string.key_sound_deep),
    }

    /**
     * The ways a sound can take to the speaker. Phones treat them differently, and which one is fast can only be found out
     * on the phone itself, see [ClickSpeedTest]. [usage] is the number in AAudio.h
     */
    enum class Way(val key: String, val usage: Int, @StringRes val title: Int) {
        SYSTEM("system", 13, R.string.click_way_system),
        GAME("game", 14, R.string.click_way_game),
        MEDIA("media", 1, R.string.click_way_media),
        POOL("pool", 0, R.string.click_way_pool),
        /** Not our sound at all: what most keyboards do. */
        ANDROID("android", 0, R.string.click_way_android);

        companion object {
            fun of(key: String?) = entries.firstOrNull { it.key == key } ?: SYSTEM
        }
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
    private var wantedWay = Way.SYSTEM
    @Volatile internal var openedWay: Way? = null
        private set
    /** The game and media ways follow the media volume. This keeps the keys as loud as the System slider says. */
    @Volatile private var gain = 1f
    private var pool: ClickPool? = null

    /** Gets the sound going, called when the keyboard opens and when a setting changes. Does nothing if it already goes. */
    fun prepare(context: Context, style: Style, inHeadphones: Boolean, way: Way) {
        val appContext = context.applicationContext
        lastPress = SystemClock.uptimeMillis()
        worker.execute {
            quiet = !inHeadphones && headphonesConnected(appContext)
            wanted = if (quiet) null else style
            gain = gainOf(appContext, way)
            wantedWay = if (gain < 0) Way.SYSTEM else way
            if (gain < 0) gain = 1f
            app = appContext
            if (quiet) shut() else run()
        }
    }

    /**
     * Plays the sound of a key, [x] is where it is from left (0) to right (1). A key always sounds the same.
     * @return false only if this phone can't play our sounds at all. When Android refuses for a moment that is no reason
     * to use its own click instead: it sounds different, and skips keys in fast typing.
     */
    fun press(context: Context, style: Style, kind: Int, volume: Float, x: Float, inHeadphones: Boolean, way: Way): Boolean {
        if (broken) return false
        if (quiet) return true
        val now = SystemClock.uptimeMillis()
        lastPress = now
        val pan = (x.coerceIn(0f, 1f) - 0.5f) * 0.5f
        val left = volume * gain * (1f - pan.coerceAtLeast(0f))
        val right = volume * gain * (1f + pan.coerceAtMost(0f))
        val touched = touchedAt
        presses++
        if (state == State.RUNNING && send(kind, left, right, touched)) return true
        prepare(context, style, inHeadphones, way)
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
        synchronized(this) { if (openedWay == Way.POOL) pool?.play(kind, left, right) == true else press(kind, left, right, touched) }

    private var app: Context? = null

    /** How much softer to play so that [way] is as loud as a system sound, or -1 if it couldn't be heard. */
    private fun gainOf(context: Context, way: Way): Float {
        if (way != Way.GAME && way != Way.MEDIA) return 1f
        val audio = context.getSystemService(AudioManager::class.java)
        fun loud(stream: Int) = audio.getStreamVolumeDb(stream, audio.getStreamVolume(stream), AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        return try { gainFor(loud(AudioManager.STREAM_SYSTEM), loud(AudioManager.STREAM_MUSIC)) } catch (e: Exception) { 1f }
    }

    /** Both in dB. When media is a lot softer than the keys should be, the keys can't make up for it. */
    internal fun gainFor(system: Float, media: Float): Float = when {
        media.isNaN() || system.isNaN() -> 1f
        system < -90 -> 0f
        media < system - 12 -> -1f
        else -> 10f.pow((system - media) / 20).coerceAtMost(1f)
    }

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
        val way = Way.of(context.prefs().getString(Settings.PREF_KEYPRESS_SOUND_WAY, null))
        val heard = context.prefs().getString(Settings.PREF_CLICK_SPEED_RESULT, null)
        return "way ${way.key}, $output, ${facts()}${ways?.let { ". Ways: $it" } ?: ""}${heard?.let { ". Heard: $it" } ?: ""}"
    }

    private fun run(attempt: Int = 0) {
        val style = wanted ?: return
        if (broken) return
        if (!libraryLoaded) {
            broken = true
            return
        }
        if (openedStyle == style && openedWay == wantedWay && (pool != null || isAlive())) {
            if (state == State.RUNNING) return
            if (state == State.RESTING && (pool != null || start())) return running()
        }
        state = State.CLOSED
        if (wantedWay == Way.POOL) {
            shut()
            pool = ClickPool(app ?: return) { kind -> samples(style.id, kind) }
            openedStyle = style
            openedWay = Way.POOL
            return running()
        }
        pool?.close()
        pool = null
        // the fast way first, else the ordinary one, which has the same sound
        if (open(style.id, true, wantedWay.usage) && start() || open(style.id, false, wantedWay.usage) && start()) {
            openedStyle = style
            openedWay = wantedWay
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
                    if (pool == null) pause()
                }
            }
        }, inMs, TimeUnit.MILLISECONDS)
    }

    private fun shut() {
        state = State.CLOSED
        openedStyle = null
        openedWay = null
        pool?.close()
        pool = null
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

    private external fun open(style: Int, fast: Boolean, usage: Int): Boolean
    private external fun samples(style: Int, kind: Int): ShortArray
    private external fun isAlive(): Boolean
    private external fun start(): Boolean
    private external fun pause()
    private external fun nativeClose()
    private external fun press(kind: Int, left: Float, right: Float, touchedMs: Long): Boolean
    private external fun facts(): String
    private external fun device(): Int
    private external fun measure(usage: Int): Int
}
