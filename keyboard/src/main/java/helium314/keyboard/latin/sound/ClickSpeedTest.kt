// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.sound

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import helium314.keyboard.latin.sound.KeyClick.Way
import helium314.keyboard.latin.utils.Log
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Plays the click every [Way] there is and listens with the microphone when it really comes out of the phone. What it hears
 * stays in memory for these seconds only. The numbers include the way through the microphone, which is the same for all.
 */
object ClickSpeedTest {
    /** [ms] is null when the click wasn't heard. */
    class Result(val way: Way, val ms: Int?, val afterPauseMs: Int?)

    private const val RATE = 48000
    private const val CLICKS = 6
    private const val BETWEEN_MS = 450L
    private const val PAUSE_MS = 2500L
    private const val SECONDS = 60
    /** Our usual way stays unless another is faster by an amount that someone could notice. */
    private const val WORTH_MS = 8

    /** Needs the microphone permission. [step] and [done] are called on another thread; [done] gets null if it couldn't listen. */
    fun run(context: Context, step: (Way) -> Unit, done: (List<Result>?) -> Unit) = thread(name = "ClickSpeed") {
        val results = try { measure(context.applicationContext, step) } catch (e: Exception) {
            Log.w("ClickSpeedTest", "could not measure", e)
            null
        }
        KeyClick.close()
        done(results)
    }

    @SuppressLint("MissingPermission")
    private fun measure(context: Context, step: (Way) -> Unit): List<Result>? {
        val audio = context.getSystemService(AudioManager::class.java)
        val plain = audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val recorder = AudioRecord(
            if (plain) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION,
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, RATE * 2
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) return recorder.release().let { null }
        val heard = ShortArray(RATE * SECONDS)
        var count = 0
        var listening = true
        recorder.startRecording()
        val reader = thread(name = "ClickSpeedMic") {
            while (listening && count < heard.size) {
                val read = recorder.read(heard, count, minOf(RATE / 50, heard.size - count))
                if (read <= 0) break
                count += read
            }
        }
        val clicks = mutableListOf<Triple<Way, Boolean, Long>>()
        val stamp = AudioTimestamp()
        var known: Boolean
        try {
            Thread.sleep(500)
            for (way in Way.entries) {
                step(way)
                KeyClick.prepare(context, KeyClick.Style.CRISP, true, way)
                var waited = 0
                while (way != Way.ANDROID && KeyClick.openedWay != way && waited < 3000) {
                    Thread.sleep(50)
                    waited += 50
                }
                Thread.sleep(600) // it is open now, and settles
                // with media turned down that way would be too soft, and isn't used
                if (way != Way.ANDROID && KeyClick.openedWay != way) continue
                fun click(afterPause: Boolean) {
                    clicks += Triple(way, afterPause, System.nanoTime())
                    if (way == Way.ANDROID) audio.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 1f)
                    else KeyClick.press(context, KeyClick.Style.CRISP, KeyClick.LETTER, 0.8f, 0.5f, true, way)
                    Thread.sleep(BETWEEN_MS)
                }
                repeat(CLICKS) { click(false) }
                Thread.sleep(PAUSE_MS)
                click(true)
            }
            known = recorder.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
        } finally {
            listening = false
            reader.join(1000)
            recorder.stop()
            recorder.release()
        }
        if (!known || count < RATE) return null
        val sound = heard.copyOf(count)
        return Way.entries.map { way ->
            fun times(afterPause: Boolean) = clicks.filter { it.first == way && it.second == afterPause }.mapNotNull { (_, _, at) ->
                onset(sound, (stamp.framePosition + (at - stamp.nanoTime) * RATE / 1_000_000_000L).toInt())
            }
            // the first one may still be waking things up
            val usual = times(false).let { if (it.size == CLICKS) it.drop(1) else it }
            Result(way, if (usual.size >= 3) usual.sorted()[usual.size / 2] else null, times(true).firstOrNull())
        }
    }

    /** How many ms after the sample [from] a click begins, or null if there is none that stands out from the room. */
    internal fun onset(sound: ShortArray, from: Int): Int? {
        val ms = RATE / 1000
        val before = 80
        val after = 400
        val start = from - before * ms
        if (start < 2 || from + after * ms > sound.size) return null
        // only what is sharp: voices and fans are much slower than a click
        val loud = FloatArray(before + after) { block ->
            var sum = 0.0
            for (i in start + block * ms until start + (block + 1) * ms) {
                val sharp = sound[i] - 2.0 * sound[i - 1] + sound[i - 2]
                sum += sharp * sharp
            }
            sqrt(sum / ms).toFloat()
        }
        val room = loud.take(before).max()
        val peak = loud.drop(before).max()
        if (peak < 4 * room || peak < 20) return null
        return (before until before + after).first { loud[it] > maxOf(peak * 0.25f, room * 2) } - before
    }

    /** The way to use from now on, or null when nothing of ours was heard. */
    fun best(results: List<Result>): Way? {
        // Android's own click is only there to compare: it is another sound, and the phone decides how it goes
        val ours = results.filter { it.way != Way.ANDROID && it.ms != null }
        val fastest = ours.minByOrNull { it.ms!! } ?: return null
        val usual = ours.firstOrNull { it.way == Way.SYSTEM }
        return if (usual != null && abs(usual.ms!! - fastest.ms!!) < WORTH_MS) Way.SYSTEM else fastest.way
    }

    fun summary(results: List<Result>) = results.joinToString {
        "${it.way.key} ${it.ms ?: "?"} ms (after a pause ${it.afterPauseMs ?: "?"})"
    }
}
