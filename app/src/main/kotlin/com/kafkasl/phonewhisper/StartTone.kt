package com.kafkasl.phonewhisper

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** Two soft rising notes, made in code, that say "go ahead and talk". */
object StartTone {
    private const val RATE = 48000
    private const val LENGTH_MS = 210

    internal fun samples(): ShortArray {
        val out = ShortArray(RATE * LENGTH_MS / 1000)
        fun note(hz: Double, startMs: Int, lengthMs: Int) {
            val from = RATE * startMs / 1000
            val count = min(RATE * lengthMs / 1000, out.size - from)
            for (i in 0 until count) {
                val t = i.toDouble() / RATE
                val attack = min(1.0, t / 0.008)
                val release = min(1.0, (count - i) / (RATE * 0.02))
                val tone = sin(2 * PI * hz * t) + 0.18 * sin(4 * PI * hz * t)
                out[from + i] = (out[from + i] + tone * attack * release * exp(-t * 11) * 7000).toInt()
                    .coerceIn(-32767, 32767).toShort()
            }
        }
        note(587.33, 0, 110)
        note(880.0, 85, 125)
        return out
    }

    /** Plays the tone and returns once it has finished, so the microphone never hears it. Never throws. */
    fun playAndWait() {
        val pcm = samples()
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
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
            val giveUp = SystemClock.elapsedRealtime() + LENGTH_MS + 350
            while (track.playbackHeadPosition < pcm.size && SystemClock.elapsedRealtime() < giveUp) Thread.sleep(10)
            Thread.sleep(40)
        } catch (_: Exception) {
        } finally {
            track.release()
        }
    }
}
