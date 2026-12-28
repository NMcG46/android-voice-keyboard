package com.kafkasl.phonewhisper

import org.junit.Assert.assertEquals
import org.junit.Test

class AlreadyCleanTest {
    private fun clean(raw: String, style: String = "", language: String = "en") =
        Cleanup.isAlreadyClean(raw, Cleanup.offline(raw, emptyList()), style, language)

    @Test fun `only short tidy sentences skip cleanup`() {
        for (s in listOf("See you Thursday at noon.", "Can you send me the invoice today?", "Thanks for coming by yesterday. The windows look great.", "Wow, nice job.")) {
            assertEquals(s, true, clean(s))
        }
        for (s in listOf("um see you Thursday", "See you Tuesday, no, Thursday.", "See you Tuesday, actually Thursday.", "See you you soon.",
            "See you Thursday", "see you Thursday.", "It's like really good.", "Meet me at five, sorry, six.", "Nos vemos mañana.",
            "word ".repeat(26).trim().replaceFirstChar { 'W' } + ".")) {
            assertEquals(s, false, clean(s))
        }
        assertEquals(false, clean("See you Thursday.", style = "all lowercase"))
        assertEquals(false, clean("Hasta luego.", language = "es"))
    }
}
