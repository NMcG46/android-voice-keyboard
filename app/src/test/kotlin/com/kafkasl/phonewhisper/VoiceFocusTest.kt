package com.kafkasl.phonewhisper

import helium314.keyboard.latin.voice.KeyboardDictation.Hearing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class VoiceFocusTest {
    /** A buzz that comes and goes like syllables, at [db] when loudest. */
    private fun talk(seconds: Double, db: Double, noiseDb: Double = -75.0): ByteArray {
        val rnd = java.util.Random(1)
        val a = 32768 * 10.0.pow(db / 20) * sqrt(2.0)
        val noise = 32768 * 10.0.pow(noiseDb / 20)
        val n = (seconds * 16000).toInt()
        return ByteArray(n * 2).also { out ->
            for (i in 0 until n) {
                val on = maxOf(0.0, sin(2 * PI * 3 * i / 16000))
                val v = (a * on * sin(2 * PI * 200 * i / 16000) + noise * rnd.nextGaussian()).toInt().coerceIn(-32768, 32767)
                out[i * 2] = v.toByte(); out[i * 2 + 1] = (v shr 8).toByte()
            }
        }
    }

    private fun loudest(pcm: ByteArray, from: Int = 0, to: Int = pcm.size): Double = (from until to - 512 step 512).maxOf { at ->
        var sum = 0.0
        for (i in at until at + 512 step 2) {
            val v = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)
            sum += v.toDouble() * v
        }
        20 * log10(sqrt(sum / 256) / 32768 + 1e-9)
    }

    @Test fun `quiet speech is lifted and loud speech is left alone`() {
        val quiet = talk(3.0, -46.0)
        val f = VoiceFocus()
        f.process(quiet, quiet.size)
        assertTrue("${loudest(quiet, 32000)}", loudest(quiet, 32000) in -26.0..-15.0)
        assertTrue(f.speaking)
        val loud = talk(3.0, -12.0)
        VoiceFocus().process(loud, loud.size)
        assertTrue(loudest(loud, 32000) in -14.0..-10.0)
    }

    @Test fun `a softer voice behind the owner is turned down`() {
        val mix = talk(3.0, -30.0) + talk(3.0, -52.0)
        val f = VoiceFocus()
        f.process(mix, mix.size)
        val gap = loudest(mix, 32000, 96000) - loudest(mix, 96000 + 32000)
        assertTrue("$gap", gap > 30)
        assertFalse(f.speaking)
    }

    @Test fun `silence and steady noise are not speech`() {
        for (noise in listOf(-90.0, -65.0, -45.0)) {
            val still = talk(3.0, -120.0, noise)
            val f = VoiceFocus()
            f.process(still, still.size)
            if (noise < -50) assertTrue("$noise ${f.voicedMs}", f.voicedMs < VoiceFocus.MIN_SPEECH_MS)
            assertFalse(f.speaking && noise < -50)
        }
        val empty = ByteArray(6400)
        VoiceFocus().process(empty, empty.size)
        assertEquals(0, empty.count { it != 0.toByte() })
    }

    /** What the sign says at the end of each piece of [sound], and every change on the way. */
    private fun signs(vararg sound: ByteArray, remembered: Double = Double.NaN, words: (Int) -> Boolean = { false }): Pair<List<Hearing>, List<Hearing>> {
        val f = VoiceFocus(rememberedDb = remembered)
        val sign = HearingSign()
        val all = mutableListOf(Hearing.LISTENING)
        var ms = 0
        val ends = sound.map { pcm ->
            for (at in 0 until pcm.size - 1023 step 1024) {
                val part = pcm.copyOfRange(at, at + 1024)
                val dead = part.all { it == 0.toByte() }
                f.process(part, part.size)
                ms += 32
                val now = sign.feed(32, f.voicedMs, f.faintMs, words(ms), dead)
                if (now != all.last()) all += now
            }
            all.last()
        }
        return ends to all
    }

    @Test fun `the keyboard says what the microphone really hears`() {
        assertEquals(listOf(Hearing.HEARD), signs(talk(3.0, -35.0)).first)
        val soft = signs(talk(5.0, -58.0, -90.0)).first
        assertEquals(listOf(Hearing.FAINT), soft)
        assertEquals("far below the usual voice", listOf(Hearing.FAINT), signs(talk(5.0, -50.0), remembered = -28.0).first)
        assertEquals(listOf(Hearing.LISTENING, Hearing.NOTHING), signs(talk(3.0, -120.0), talk(3.0, -120.0)).first)
        assertEquals("a dead microphone", listOf(Hearing.NOTHING), signs(ByteArray(32000 * 5 / 2)).first)
    }

    @Test fun `a pause to think is not a complaint, and words count as heard`() {
        val (ends, all) = signs(talk(3.0, -35.0), talk(6.0, -120.0), talk(6.0, -120.0), talk(1.0, -35.0))
        assertEquals(listOf(Hearing.LISTENING, Hearing.NOTHING, Hearing.HEARD), ends.drop(1))
        assertEquals("no flicker: $all", listOf(Hearing.LISTENING, Hearing.HEARD, Hearing.LISTENING, Hearing.NOTHING, Hearing.HEARD), all)
        assertFalse(Hearing.FAINT in signs(talk(6.0, -58.0, -90.0), words = { it % 960 == 0 }).second)
    }

    /** With FOCUS_DIR set, runs every *.pcm there through the real thing, for listening and scoring elsewhere. */
    @Test fun `process recordings`() {
        val dir = System.getenv("FOCUS_DIR") ?: return
        File(dir).listFiles { f -> f.name.endsWith(".pcm") }!!.forEach { f ->
            val pcm = f.readBytes()
            val focus = VoiceFocus()
            for (at in pcm.indices step 2048) {
                val part = pcm.copyOfRange(at, minOf(at + 2048, pcm.size))
                focus.process(part, part.size)
                part.copyInto(pcm, at)
            }
            File(dir, f.nameWithoutExtension + ".out").writeBytes(pcm)
            println("${f.name} voiced ${focus.voicedMs} ms, level ${focus.voiceDb}")
        }
    }
}
