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

/** Quiet, warm sounds, made in code, that say "go ahead and talk". */
enum class StartSound(val label: String) {
    PAIR("Soft pair"),
    NOTE("Single warm note"),
    RISE("Gentle rise"),
    OFF("No sound");

    /** Made once, because it would otherwise hold up every start. */
    private val made by lazy { make() }
    internal fun samples(): ShortArray = made

    private fun make(): ShortArray = when (this) {
        PAIR -> mix(190, Note(392.0, 392.0, 0, 120, 0.11), Note(523.25, 523.25, 75, 115, 0.11))
        NOTE -> mix(150, Note(440.0, 440.0, 0, 150, 0.13))
        RISE -> mix(150, Note(330.0, 494.0, 0, 150, 0.12))
        OFF -> ShortArray(0)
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

object StartTone {
    internal const val RATE = 48000

    /** False on silent, on vibrate, and with the media volume at zero. */
    fun canPlay(ctx: Context): Boolean {
        val audio = ctx.getSystemService(AudioManager::class.java)
        return audio.ringerMode == AudioManager.RINGER_MODE_NORMAL && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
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

    private const val MIC_DELAY_MS = 80L

    /** Returns once the sound has finished. Returns at once when the phone is muted or the sound is off. Never throws. */
    fun playAndWait(ctx: Context) {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        val sound = DictationPrefs.startSound(prefs)
        if (sound == StartSound.OFF || !canPlay(ctx)) return
        val pcm = sound.samples()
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
            track.play()
            val giveUp = SystemClock.elapsedRealtime() + pcm.size * 1000L / RATE + 350
            while (track.playbackHeadPosition < pcm.size && SystemClock.elapsedRealtime() < giveUp) Thread.sleep(4)
            Thread.sleep(30)
        } catch (_: Exception) {
        } finally {
            track.release()
        }
    }
}
