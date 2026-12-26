package com.kafkasl.phonewhisper

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Lifts quiet speech to a comfortable level and turns down sound that is clearly further away than the person
 * holding the phone. Android delivers speech-recognition audio with no volume adjustment at all, so normal
 * talking at arm's length arrives very quiet.
 *
 * It judges by loudness only: someone talking close by, or as loudly as the owner, still gets through.
 * It waits a third of a second before turning anything down, so soft word endings survive. Used from one thread.
 */
class VoiceFocus(private val hushOthers: Boolean = true, rememberedDb: Double = Double.NaN) {
    /** How loud the owner's voice is before any boost, or NaN before the first word. */
    var voiceDb = rememberedDb
        private set
    /** True while the owner is talking, and for a moment after. Read from any thread. */
    @Volatile var speaking = false
        private set
    /** How long anyone has been heard talking. */
    @Volatile var voicedMs = 0
        private set

    /** The part of [voicedMs] that was too soft to be sure of the words. */
    @Volatile var faintMs = 0
        private set

    private var floorDb = START_FLOOR_DB
    private var gainDb = if (voiceDb.isNaN()) START_GAIN_DB else (TARGET_DB - voiceDb).coerceIn(0.0, MAX_GAIN_DB)
    /** Frames since the owner last talked, and since anything was as loud as the owner. */
    private var quietFrames = 1000
    private var softFrames = 0
    private var lastFactor = 10.0.pow(gainDb / 20)

    /** Adjusts [length] bytes of 16 kHz 16-bit little-endian audio in place. */
    fun process(pcm: ByteArray, length: Int) {
        var at = 0
        while (at + 1 < length) {
            val end = minOf(at + FRAME * 2, length - length % 2)
            frame(pcm, at, end)
            at = end
        }
    }

    private fun frame(pcm: ByteArray, from: Int, to: Int) {
        val n = (to - from) / 2
        var sum = 0.0
        var peak = 1
        for (i in from until to step 2) {
            val v = sample(pcm, i)
            sum += v.toDouble() * v
            peak = maxOf(peak, abs(v))
        }
        val db = 20 * log10((sqrt(sum / n) / 32768).coerceAtLeast(1e-6))
        // The room's own noise: drops at once in a pause, and climbs slowly.
        floorDb = if (db < floorDb) floorDb + (db - floorDb) * 0.3 else minOf(db, floorDb + 0.05)

        val voice = db > floorDb + VOICE_ABOVE_FLOOR_DB && db > MIN_VOICE_DB
        if (voice) {
            voicedMs += n * 1000 / RATE
            voiceDb = when {
                voiceDb.isNaN() -> db
                db > voiceDb -> voiceDb + (db - voiceDb) * 0.4
                else -> voiceDb - 0.01
            }
        }
        val near = db > voiceDb - NEAR_RANGE_DB
        if (voice && (!near || db < FAINT_DB)) faintMs += n * 1000 / RATE
        softFrames = if (near) 0 else softFrames + 1
        quietFrames = if (voice && near) 0 else quietFrames + 1
        speaking = quietFrames < SPEAKING_HOLD

        if (!voiceDb.isNaN()) gainDb += ((TARGET_DB - voiceDb).coerceIn(0.0, MAX_GAIN_DB) - gainDb) * 0.1
        val hush = if (hushOthers && !voiceDb.isNaN() && softFrames > OPEN_HOLD) HUSH_DB else 0.0
        val wanted = minOf(10.0.pow((gainDb - hush) / 20), 30000.0 / peak)
        // Opens within one frame so no word loses its start, and closes gently.
        val factor = if (wanted > lastFactor) wanted else lastFactor + (wanted - lastFactor) * 0.25
        val safe = minOf(factor, 32000.0 / peak)
        for (i in 0 until n) {
            val f = lastFactor + (safe - lastFactor) * minOf(1.0, i / (n * 0.25))
            val v = (sample(pcm, from + i * 2) * f).toInt().coerceIn(-32767, 32767)
            pcm[from + i * 2] = v.toByte()
            pcm[from + i * 2 + 1] = (v shr 8).toByte()
        }
        lastFactor = safe
    }

    private fun sample(pcm: ByteArray, at: Int) = (pcm[at + 1].toInt() shl 8) or (pcm[at].toInt() and 0xFF)

    companion object {
        private const val RATE = 16000
        private const val FRAME = 256
        private const val TARGET_DB = -20.0
        private const val START_GAIN_DB = 10.0
        private const val MAX_GAIN_DB = 26.0
        private const val START_FLOOR_DB = -70.0
        private const val MIN_VOICE_DB = -64.0
        private const val VOICE_ABOVE_FLOOR_DB = 9.0
        /** Sound this much softer than the owner counts as background. */
        private const val NEAR_RANGE_DB = 18.0
        /** Softer than this, even the strongest boost leaves a voice quiet. */
        private const val FAINT_DB = -55.0
        private const val HUSH_DB = 34.0
        private const val OPEN_HOLD = 18
        private const val SPEAKING_HOLD = 30
        /** Less than this is a click or a bump, not a word. */
        const val MIN_SPEECH_MS = 90
        /** The owner's usual loudness, so the next dictation starts at the right level. */
        @Volatile var lastVoiceDb = Double.NaN
    }
}
