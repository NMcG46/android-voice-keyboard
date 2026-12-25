package com.kafkasl.phonewhisper

import com.voicerewriter.textproc.VocabEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationTest {
    private val words = DictationPrefs.parseWords("Zentrova = zen trova, sent rover\n\nBlue Harbor Co\n = junk")

    @Test fun `word list parses names and mishearings`() {
        assertEquals(listOf("Zentrova", "Blue Harbor Co"), words.map { it.canonical })
        assertEquals(listOf("zen trova", "sent rover"), words[0].aliases)
        assertTrue(DictationPrefs.parseWords("").isEmpty())
    }

    @Test fun `offline cleanup fixes fillers, corrections and names`() {
        assertEquals("Let's meet Thursday.", Cleanup.offline("um let's meet Tuesday, I mean Thursday.", words))
        assertEquals("I ordered it from Zentrova.", Cleanup.offline("i ordered it from zen trova.", words))
        assertEquals("Call Blue Harbor Co today.", Cleanup.offline("uh call blue harbor co today.", words))
    }

    @Test fun `offline cleanup leaves ordinary speech alone`() {
        for (s in listOf("I actually like it.", "I'm sorry to hear that.", "What do you mean by that?")) {
            assertEquals(s, Cleanup.offline(s, words))
        }
    }

    @Test fun `prompt carries words and style only when set`() {
        val plain = Cleanup.prompt("BASE", emptyList(), "")
        assertFalse(plain.contains("Names and terms"))
        assertFalse(plain.contains("writing style:"))
        val full = Cleanup.prompt("BASE", listOf(VocabEntry("Zentrova", listOf("zen trova"))), "Short and warm")
        assertTrue(full.contains("- Zentrova (often misheard as: zen trova)"))
        assertTrue(full.endsWith("The speaker's writing style: Short and warm"))
    }

    @Test fun `leading space is added only when needed`() {
        assertEquals("hi", Cleanup.withLeadingSpace(null, -1, "hi"))
        assertEquals(" hi", Cleanup.withLeadingSpace("Hey,", 4, "hi"))
        assertEquals("hi", Cleanup.withLeadingSpace("Hey, ", 5, "hi"))
        assertEquals("hi", Cleanup.withLeadingSpace("Hey", 0, "hi"))
        assertEquals(", hi", Cleanup.withLeadingSpace("Hey", 3, ", hi"))
    }

    @Test fun `time limit stays in range`() {
        assertEquals(120, DictationPrefs.parseMaxSeconds(null))
        assertEquals(120, DictationPrefs.parseMaxSeconds("abc"))
        assertEquals(10, DictationPrefs.parseMaxSeconds("1"))
        assertEquals(600, DictationPrefs.parseMaxSeconds("9999"))
    }

    @Test fun `release parsing finds the apk and rejects junk`() {
        val json = """{"tag_name":"v12","assets":[{"name":"notes.txt","browser_download_url":"x"},
            {"name":"hold-to-talk.apk","browser_download_url":"https://example.com/a.apk"}]}"""
        assertEquals(Updater.Release(12, "https://example.com/a.apk"), Updater.parseRelease(json))
        assertNull(Updater.parseRelease("""{"tag_name":"v12","assets":[]}"""))
        assertNull(Updater.parseRelease("""{"message":"Not Found"}"""))
    }
}
