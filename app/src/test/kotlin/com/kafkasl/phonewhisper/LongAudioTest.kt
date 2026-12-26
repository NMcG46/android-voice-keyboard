package com.kafkasl.phonewhisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LongAudioTest {
    @Test fun `long recordings are cut at pauses and lose nothing`() {
        val rate = 16000
        // Talking for 30 seconds with a short pause every 3, and silence at both ends.
        val a = FloatArray(34 * rate) { i ->
            val t = i / rate.toFloat() - 2
            if (t < 0 || t > 30 || t % 3 > 2.7f) 0f else 0.1f * if (i / 40 % 2 == 0) 1 else -1
        }
        val pieces = LocalTranscriber.pieces(a, rate, 8.5)
        assertTrue(pieces.size in 4..8)
        assertTrue(pieces.all { it.last - it.first <= 8.5 * rate })
        pieces.zipWithNext { x, y -> assertEquals(x.last + 1, y.first); assertEquals(0f, a[x.last]) }
        assertTrue(pieces.first().first in rate..2 * rate && pieces.last().last in 31 * rate..33 * rate)
        assertEquals(emptyList<IntRange>(), LocalTranscriber.pieces(FloatArray(rate), rate, 8.5))
        assertEquals("See you there on Friday. Bring Sam.", LocalTranscriber.joinPieces(listOf("See you there.", "", "on Friday.", "Bring Sam.")))
    }
}
