package com.kafkasl.phonewhisper

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** Short, warm sounds, made in code, that say "go ahead and talk". The first is the one everybody starts with. */
enum class StartSound(val label: String) {
    MARIMBA("Wooden marimba"),
    KALIMBA("Thumb piano"),
    GUITAR("Plucked string"),
    PAIR("Soft pair"),
    NOTE("Single warm note"),
    RISE("Gentle rise"),
    OFF("No sound");

    /** Made once, because it would otherwise hold up every start. */
    private val made by lazy { make() }
    internal fun samples(): ShortArray = made

    private fun make(): ShortArray = when (this) {
        MARIMBA -> strike(WOOD, 0.0025, 0.10)
        KALIMBA -> strike(TINE, 0.0015, 0.05)
        GUITAR -> pluck()
        PAIR -> mix(190, Note(587.33, 587.33, 0, 120, 0.26), Note(783.99, 783.99, 75, 115, 0.26))
        NOTE -> mix(150, Note(659.26, 659.26, 0, 150, 0.30))
        RISE -> mix(150, Note(494.0, 740.0, 0, 150, 0.28))
        OFF -> ShortArray(0)
    }

    /** Two rising notes on something real, each struck by a soft mallet or a thumb. */
    private fun strike(rings: List<Ring>, attack: Double, knock: Double): ShortArray {
        val out = DoubleArray(StartTone.RATE * STRUCK_MS / 1000)
        val soft = java.util.Random(7)
        notes { from, hz ->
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

    private inline fun notes(play: (from: Int, hz: Double) -> Unit) {
        play(0, 620.0)
        play(StartTone.RATE * SECOND_NOTE_MS / 1000, 930.0)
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

    /** False on silent and with the media volume at zero. On vibrate it plays, as other media does. */
    fun canPlay(ctx: Context): Boolean {
        val audio = ctx.getSystemService(AudioManager::class.java)
        return audio.ringerMode != AudioManager.RINGER_MODE_SILENT && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
    }

    /** Whether the microphone can still hear the start sound. */
    class Playing(@Volatile internal var over: Boolean)

    /**
     * Plays the chosen sound while the microphone is already recording, so the first word is never lost under it.
     * What is recorded meanwhile goes to Google and the recording, but must not count as a voice or move the bars.
     */
    fun play(ctx: Context): Playing {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        if (DictationPrefs.startSound(prefs) == StartSound.OFF || !canPlay(ctx)) return Playing(true)
        return Playing(false).also {
            thread(name = "start-tone") {
                playAndWait(ctx)
                // What the microphone picked up last is still on its way.
                Thread.sleep(MIC_DELAY_MS)
                it.over = true
            }
        }
    }

    private const val WAKE_MS = 60
    private const val MIC_DELAY_MS = 80L

    /** Returns once the sound has finished. Returns at once when the phone is muted or the sound is off. Never throws. */
    fun playAndWait(ctx: Context) {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        val sound = DictationPrefs.startSound(prefs)
        if (sound == StartSound.OFF || !canPlay(ctx)) return
        // A speaker that was asleep swallows the first moment, so that moment is silent.
        val pcm = ShortArray(RATE * WAKE_MS / 1000) + sound.samples()
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
        } catch (_: Exception) {
            return
        }
        try {
            track.write(pcm, 0, pcm.size)
            val began = SystemClock.elapsedRealtime()
            track.play()
            val giveUp = began + pcm.size * 1000L / RATE + 800
            while (track.playbackHeadPosition < pcm.size && SystemClock.elapsedRealtime() < giveUp) Thread.sleep(4)
            Thread.sleep(30)
            val audio = ctx.getSystemService(AudioManager::class.java)
            Diag.log(ctx, "start sound took ${SystemClock.elapsedRealtime() - began} ms, ${track.playbackHeadPosition * 100 / pcm.size}% played, " +
                "media volume ${audio.getStreamVolume(AudioManager.STREAM_MUSIC)} of ${audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}")
        } catch (_: Exception) {
        } finally {
            track.release()
        }
    }
}
