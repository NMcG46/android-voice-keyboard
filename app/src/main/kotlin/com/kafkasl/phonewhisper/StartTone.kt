package com.kafkasl.phonewhisper

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import helium314.keyboard.latin.sound.KeyClick
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Short, warm sounds, made in code, that say "go ahead and talk". The first is the one everybody starts with. */
enum class StartSound(val label: String) {
    KALIMBA("Thumb piano"),
    MARIMBA("Marimba"),
    GUITAR("Plucked string"),
    PAIR("Soft pair"),
    NOTE("Single warm note"),
    RISE("Gentle rise"),
    OFF("No sound");

    /** Made once, because it would otherwise hold up every start. */
    private val made by lazy { make() }
    internal fun samples(): ShortArray = made

    private fun make(): ShortArray = when (this) {
        // High and metallic with no knock, so it can't be taken for a key: those are short and mostly wooden.
        KALIMBA -> strike(TINE, 0.0010, 0.0, 880.0)
        MARIMBA -> strike(WOOD, 0.0025, 0.10)
        GUITAR -> pluck()
        PAIR -> mix(190, Note(587.33, 587.33, 0, 120, 0.26), Note(783.99, 783.99, 75, 115, 0.26))
        NOTE -> mix(150, Note(659.26, 659.26, 0, 150, 0.30))
        RISE -> mix(150, Note(494.0, 740.0, 0, 150, 0.28))
        OFF -> ShortArray(0)
    }

    /** Two rising notes on something real, each struck by a soft mallet or a thumb. */
    private fun strike(rings: List<Ring>, attack: Double, knock: Double, low: Double = 620.0): ShortArray {
        val out = DoubleArray(StartTone.RATE * STRUCK_MS / 1000)
        val soft = java.util.Random(7)
        notes(low) { from, hz ->
            var thud = 0.0
            for (i in from until out.size) {
                val t = (i - from).toDouble() / StartTone.RATE
                val open = min(1.0, t / attack).let { it * it * (3 - 2 * it) }
                var v = 0.0
                for (r in rings) v += r.loudness * exp(-t * r.fade) * sin(2 * PI * hz * r.ratio * t)
                // The touch of the mallet itself, dull and gone at once.
                thud += (soft.nextGaussian() - thud) * 0.12
                out[i] += open * (v + knock * thud * exp(-t * 260) * 4)
            }
        }
        return finished(out)
    }

    /** Two plucked strings: a burst that runs round a loop and loses its brightness, as a string does. */
    private fun pluck(): ShortArray {
        val out = DoubleArray(StartTone.RATE * STRUCK_MS / 1000)
        val hand = java.util.Random(3)
        notes { from, hz ->
            val loop = StartTone.RATE / (hz / 2)
            val string = DoubleArray(loop.toInt())
            var smooth = 0.0
            for (i in string.indices) { smooth += (hand.nextGaussian() - smooth) * 0.25; string[i] = smooth }
            val middle = string.average()
            for (i in string.indices) string[i] -= middle
            var at = 0
            for (i in from until out.size) {
                val next = (at + 1) % string.size
                out[i] += string[at] * min(1.0, (i - from) / 96.0)
                string[at] = (string[at] * 0.5 + string[next] * 0.5) * 0.994
                at = next
            }
        }
        return finished(out)
    }

    private inline fun notes(low: Double = 620.0, play: (from: Int, hz: Double) -> Unit) {
        play(0, low)
        play(StartTone.RATE * SECOND_NOTE_MS / 1000, low * 1.5)
    }

    /** Fades out before the end and brings every sound to the same level. */
    private fun finished(out: DoubleArray): ShortArray {
        val fade = StartTone.RATE * 90 / 1000
        for (i in 0 until fade) out[out.size - 1 - i] *= (i.toDouble() / fade).let { it * it * (3 - 2 * it) }
        val top = out.maxOf { kotlin.math.abs(it) }
        return ShortArray(out.size) { (out[it] / top * LOUDEST).toInt().toShort() }
    }

    private class Note(val fromHz: Double, val toHz: Double, val startMs: Int, val lengthMs: Int, val loudness: Double)

    private fun mix(totalMs: Int, vararg notes: Note): ShortArray {
        val out = DoubleArray(StartTone.RATE * totalMs / 1000)
        for (n in notes) {
            val from = StartTone.RATE * n.startMs / 1000
            val count = min(StartTone.RATE * n.lengthMs / 1000, out.size - from)
            var phase = 0.0
            for (i in 0 until count) {
                val t = i.toDouble() / StartTone.RATE
                val part = i.toDouble() / count
                phase += 2 * PI * (n.fromHz + (n.toHz - n.fromHz) * part) / StartTone.RATE
                // Rounded starts and ends leave no click, and the faint low octave adds warmth.
                val attack = min(1.0, t / 0.018).let { it * it * (3 - 2 * it) }
                val release = min(1.0, (1 - part) / 0.45).let { it * it * (3 - 2 * it) }
                out[from + i] += (sin(phase) + 0.25 * sin(phase / 2)) * attack * release * exp(-t * 6) * n.loudness
            }
        }
        return ShortArray(out.size) { (out[it] * 32767).toInt().coerceIn(-32767, 32767).toShort() }
    }
}

private const val STRUCK_MS = 270
private const val SECOND_NOTE_MS = 70
private const val LOUDEST = 12500
/** A tuned wooden bar rings at its note and two octaves above, with a faint, very short third ring. */
private val WOOD = listOf(Ring(1.0, 1.0, 11.0), Ring(3.94, 0.22, 38.0), Ring(9.6, 0.07, 95.0))
/** A metal tine over a wooden box: longer, with a glassy ring that fades first. */
private val TINE = listOf(Ring(1.0, 1.0, 8.0), Ring(2.0, 0.12, 14.0), Ring(5.4, 0.16, 45.0))

/** One way an object rings when it's struck: how high above the note, how loud, and how fast it fades. */
private class Ring(val ratio: Double, val loudness: Double, val fade: Double)

object StartTone {
    internal const val RATE = 48000

    fun canPlay(ctx: Context) = whyQuiet(ctx) == null

    /** Why the sound doesn't play now, or null if it does. It is a system sound, and never goes to a car, headphones or a Bluetooth speaker. */
    fun whyQuiet(ctx: Context): String? {
        val audio = ctx.getSystemService(AudioManager::class.java)
        return when {
            audio.ringerMode == AudioManager.RINGER_MODE_SILENT -> "your phone is on silent"
            audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE -> "your phone is on vibrate"
            audio.getStreamVolume(AudioManager.STREAM_SYSTEM) == 0 -> "your system volume is at zero"
            KeyClick.headphonesConnected(ctx) -> "headphones or Bluetooth are connected"
            else -> null
        }
    }

    /** Turns the sound down by as much as the phone's volume, in dB below full, is over the limit. */
    internal fun gainFor(volume: Float): Float =
        10f.pow((LOUDEST_DB - (if (volume.isNaN()) 0f else volume)).coerceAtMost(0f) / 20)

    private fun gain(ctx: Context): Float {
        val audio = ctx.getSystemService(AudioManager::class.java)
        val volume = try {
            audio.getStreamVolumeDb(AudioManager.STREAM_SYSTEM, audio.getStreamVolume(AudioManager.STREAM_SYSTEM), AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        } catch (_: Exception) { 0f }
        return gainFor(volume)
    }

    /** Whether the microphone can still hear the start sound. */
    class Playing(@Volatile internal var over: Boolean)

    private fun now() = System.nanoTime() / 1_000_000

    private val lock = Any()
    /** The chosen sound, loaded and waiting, so a touch only has to let it go. */
    private var track: AudioTrack? = null
    private var loaded: StartSound? = null
    private var level = 0f
    /** Started by a finger on the mic, until the dictation that finger starts takes it over. */
    private var touch: Playing? = null
    private var touchedAt = 0L

    /** Loads the sound. Call when a mic comes on screen. */
    fun ready(ctx: Context) {
        val app = ctx.applicationContext
        thread(name = "start-tone-ready") {
            val sound = chosen(app)
            if (sound != StartSound.OFF) synchronized(lock) { load(app, sound) }
        }
    }

    /** A finger has landed on the mic. Plays at once, before the microphone or anything else is opened. */
    fun touched(ctx: Context) {
        val playing = begin(ctx)
        synchronized(lock) {
            touch = playing
            touchedAt = now()
        }
    }

    /** The finger only moved the mic somewhere else, so the sound fades away at once. */
    fun hush() {
        thread(name = "start-tone-hush") {
            for (step in 7 downTo 0) {
                synchronized(lock) { track?.setVolume(level * step / 8) }
                Thread.sleep(6)
            }
            synchronized(lock) {
                try { track?.pause() } catch (_: IllegalStateException) {}
                touch = null
            }
        }
    }

    /**
     * Plays the chosen sound, or carries on with the one the touch started. The microphone may already be recording:
     * what it hears of the sound goes to Google and the recording, so the first word is never lost under it, but must
     * not count as a voice or move the bars.
     */
    fun play(ctx: Context): Playing {
        synchronized(lock) {
            val started = touch
            touch = null
            if (started != null && now() - touchedAt < TOUCH_MS) return started
        }
        return begin(ctx)
    }

    /** Returns once the sound has finished. Returns at once when the phone is muted or the sound is off. Never throws. */
    fun playAndWait(ctx: Context) {
        if (start(ctx)) waitUntilOver(ctx)
    }

    private fun begin(ctx: Context): Playing {
        val app = ctx.applicationContext
        if (!start(app)) return Playing(true)
        return Playing(false).also {
            thread(name = "start-tone") {
                waitUntilOver(app)
                // What the microphone picked up last is still on its way.
                Thread.sleep(MIC_DELAY_MS)
                it.over = true
            }
        }
    }

    private fun chosen(ctx: Context) =
        DictationPrefs.startSound(ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE))

    /** False if nothing plays. */
    private fun start(ctx: Context): Boolean {
        val sound = chosen(ctx)
        if (sound == StartSound.OFF || !canPlay(ctx)) return false
        val gain = gain(ctx)
        synchronized(lock) {
            repeat(2) {
                val ready = load(ctx, sound) ?: return false
                try {
                    if (ready.playState != AudioTrack.PLAYSTATE_STOPPED) ready.stop()
                    ready.reloadStaticData()
                    level = gain
                    ready.setVolume(gain)
                    ready.play()
                    return true
                } catch (e: Exception) {
                    Diag.log(ctx, "start sound didn't play: ${e.message}")
                    // Android's sound service was restarted meanwhile, so this one is dead. A new one works.
                    drop()
                }
            }
        }
        return false
    }

    private fun drop() {
        track?.release()
        track = null
        loaded = null
    }

    private fun load(ctx: Context, sound: StartSound): AudioTrack? {
        if (loaded == sound) return track
        drop()
        val samples = sound.samples()
        val pcm = ByteArray(samples.size * 2) { (samples[it / 2].toInt() shr (it % 2 * 8)).toByte() }
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(pcm.size)
                .build().also {
                    it.write(pcm, 0, pcm.size)
                    track = it
                    loaded = sound
                }
        } catch (e: Exception) {
            Diag.log(ctx, "start sound didn't load: ${e.message}")
            null
        }
    }

    private fun waitUntilOver(ctx: Context) {
        val began = now()
        val length = chosen(ctx).samples().size
        val soonest = began + length * 1000L / RATE
        val giveUp = soonest + 500
        fun played() = try { synchronized(lock) { track?.playbackHeadPosition } ?: length } catch (_: Exception) { length }
        var first = 0L
        while (now() < giveUp) {
            val at = played()
            if (at > 0 && first == 0L) first = now() - began
            if (at >= length && now() >= soonest) break
            Thread.sleep(4)
        }
        Thread.sleep(30)
        val audio = ctx.getSystemService(AudioManager::class.java)
        Diag.log(ctx, "start sound began after $first ms, took ${now() - began} ms, " +
            "system volume ${audio.getStreamVolume(AudioManager.STREAM_SYSTEM)} of ${audio.getStreamMaxVolume(AudioManager.STREAM_SYSTEM)}, played at ${(level * 100).toInt()}%")
    }

    /** A finger that rests on the mic longer than this isn't tapping it. */
    private const val TOUCH_MS = 1500L
    private const val MIC_DELAY_MS = 80L
    /** It never gets louder than it is with the phone's volume this far below full, about an eighth. */
    private const val LOUDEST_DB = -18f
}
