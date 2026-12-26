package com.kafkasl.phonewhisper

import org.junit.Assert.assertEquals
import org.junit.Test

class NotSpeechTest {
    /** A recording with [voiceMs] of talking between two quiet stretches. */
    private fun recording(voiceMs: Int): ByteArray {
        val quiet = 4800
        val voice = voiceMs * 16
        return ByteArray(44 + (quiet * 2 + voice) * 2).also { out ->
            for (i in 0 until quiet * 2 + voice) {
                val a = if (i in quiet until quiet + voice) 6000 else 40
                val v = if (i / 40 % 2 == 0) a else -a
                out[44 + i * 2] = v.toByte(); out[45 + i * 2] = (v shr 8).toByte()
            }
        }
    }

    @Test fun `notes about the sound are never words`() {
        for (note in listOf("<noise>", "[noise]", "[No speech]", "(no speech detected)", "NO_SPEECH", "no_speech", "[BLANK_AUDIO]", "*silence*",
            "(music)", "[ Inaudible ]", "[Music playing]", "<<NOBODY_SPOKE>>", "<NOBODY_SPOKE>", "[no clear speech]"))
            assertEquals(note, "", NotSpeech.words(note, recording(5000)))
    }

    @Test fun `notes between words go and the words stay`() {
        assertEquals("see you Thursday", NotSpeech.strip("<noise> see you [noise] Thursday"))
        assertEquals("see you Thursday", NotSpeech.strip("see you Thursday ${NotSpeech.MARK}"))
    }

    @Test fun `a plain no speech needs a voice behind it`() {
        for (said in listOf("No speech", "no speech.", "No clear speech", "No speech detected.", "There is no speech in the audio.")) {
            assertEquals("", NotSpeech.words(said, recording(0)))
            assertEquals("", NotSpeech.words(said, recording(120)))
            assertEquals(said, NotSpeech.words(said, recording(2000)))
        }
        assertEquals("No speech", NotSpeech.words("No speech", recording(450)))
    }

    @Test fun `real words are left exactly as they are`() {
        for (said in listOf("There was no speech at the wedding", "Silence", "Music", "no", "Turn off the music (please)", "use a [bracket] here",
            "my_name", "the song (music) was loud", "  two  spaces *here*", "I heard a noise"))
            assertEquals(said, NotSpeech.words(said, recording(100)))
    }
}
