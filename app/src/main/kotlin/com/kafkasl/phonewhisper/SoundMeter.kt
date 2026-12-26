package com.kafkasl.phonewhisper

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * Measures how strong each part of the sound is, from low notes to high, the way an equalizer does.
 * Everything it reports comes from the audio it is fed. Steady room noise reads as nothing.
 */
class SoundMeter(val bands: Int = 12) {
    /** Strength of each band from 0 to 1, low notes first. Replaced whole, so any thread can read it. */
    @Volatile var levels = FloatArray(bands)
        private set

    private val floors = DoubleArray(bands) { START_FLOOR_DB }
    /** The measured notes in each band. A narrow band can sit between two of them, so it takes the nearest one. */
    private val first = IntArray(bands) { edge(it).toInt() }
    private val last = IntArray(bands) { maxOf(edge(it).toInt(), edge(it + 1).toInt() - 1) }
    /** High notes carry far less energy in speech, so they are lifted to be seen. */
    private val lift = DoubleArray(bands) { 3 * ln(maxOf(1.0, (edge(it) + edge(it + 1)) / 2 * HZ / 400)) / ln(2.0) }
    private val re = DoubleArray(SIZE)
    private val im = DoubleArray(SIZE)

    /** [length] bytes of 16 kHz 16-bit little-endian audio. Call from one thread. */
    fun feed(pcm: ByteArray, length: Int) {
        val samples = length / 2
        if (samples == 0) return
        val best = FloatArray(bands)
        var at = 0
        while (at < samples) {
            window(pcm, at, minOf(SIZE, samples - at), best)
            at += SIZE
        }
        levels = best
    }

    fun clear() { levels = FloatArray(bands) }

    private fun window(pcm: ByteArray, from: Int, count: Int, best: FloatArray) {
        for (i in 0 until SIZE) {
            re[i] = if (i >= count) 0.0 else {
                val b = (from + i) * 2
                ((pcm[b + 1].toInt() shl 8) or (pcm[b].toInt() and 0xFF)) / 32768.0 * HANN[i]
            }
            im[i] = 0.0
        }
        fft(re, im)
        for (band in 0 until bands) {
            var power = 0.0
            for (k in first[band]..last[band]) power += re[k] * re[k] + im[k] * im[k]
            val db = 10 * log10(power / (SIZE * SIZE / 16.0) + 1e-12) + lift[band]
            val room = floors[band]
            floors[band] = if (db < room) room + (db - room) * 0.3 else minOf(db, room + 0.08)
            best[band] = maxOf(best[band], ((db - maxOf(room + 9, QUIETEST_DB)) / RANGE_DB).coerceIn(0.0, 1.0).toFloat())
        }
    }

    /** Where a band starts, counted in steps of [HZ]. Bands widen going up, as hearing does. */
    private fun edge(band: Int) = LOWEST_HZ / HZ * (HIGHEST_HZ / LOWEST_HZ).pow(band.toDouble() / bands)

    private fun fft(re: DoubleArray, im: DoubleArray) {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t }
        }
        var len = 2
        while (len <= SIZE) {
            val step = SIZE / len
            for (i in 0 until SIZE step len) for (k in 0 until len / 2) {
                val c = COS[k * step]
                val s = SIN[k * step]
                val a = i + k
                val b = a + len / 2
                val x = re[b] * c - im[b] * s
                val y = re[b] * s + im[b] * c
                re[b] = re[a] - x; im[b] = im[a] - y
                re[a] += x; im[a] += y
            }
            len = len shl 1
        }
    }

    private companion object {
        const val SIZE = 512
        const val HZ = 16000.0 / SIZE
        const val LOWEST_HZ = 120.0
        const val HIGHEST_HZ = 5500.0
        const val START_FLOOR_DB = -60.0
        const val QUIETEST_DB = -60.0
        const val RANGE_DB = 42.0
        val HANN = DoubleArray(SIZE) { 0.5 - 0.5 * cos(2 * PI * it / SIZE) }
        val COS = DoubleArray(SIZE / 2) { cos(-2 * PI * it / SIZE) }
        val SIN = DoubleArray(SIZE / 2) { sin(-2 * PI * it / SIZE) }
    }
}
