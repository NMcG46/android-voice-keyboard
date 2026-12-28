// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.NgramContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CleanWordsTest {
    @Test fun `swearing, slurs, sexual words and insults are bad`() {
        for (word in listOf("fuck", "Fucking", "SHIT", "shitty", "bitches", "asshole", "damn", "hell", "crap", "ass", "dick", "porn", "sexy",
            "retard", "stupid", "idiot", "moron", "wtf", "stfu", "piss", "whore", "slut", "penis", "motherfucker", "fuk", "biatch"))
            assertTrue(CleanWords.isBad(word), word)
    }

    @Test fun `however they are written`() {
        for (word in listOf("sh1t", "f-u-c-k", "s h i t", "shiiit", "damnnn", "fuck's", "holy shit", "b1tch", "fück", "@sshole"))
            assertTrue(CleanWords.isBad(word), word)
        assertTrue(CleanWords.isBadAfter("kill", "yourself"))
        assertFalse(CleanWords.isBadAfter("be", "yourself"))
    }

    @Test fun `flags and words about who someone is are not brought up`() {
        val rainbowFlag = "\uD83C\uDFF3\uFE0F\u200D\uD83C\uDF08"
        val transFlag = "\uD83C\uDFF3\uFE0F\u200D\u26A7\uFE0F"
        for (text in listOf(rainbowFlag, transFlag, "gay", "Trans", "lesbian", "LGBTQ", "gay guy", "gay's")) assertTrue(CleanWords.isBad(text), text)
        for (text in listOf("\uD83C\uDFF3\uFE0F", "\uD83C\uDF08", "\uD83C\uDDFA\uD83C\uDDF8", "rainbow", "transport", "transfer", "Gayle", "guys", "pride", "partner"))
            assertFalse(CleanWords.isBad(text), text)
    }

    @Test fun `ordinary words are fine`() {
        val fine = ("class assess assistant pass grass embassy passion cassette hello shell he'll she'll analysis therapist title " +
            "document cucumber circumstance accumulate cocktail peacock Hancock Scunthorpe Essex Sussex Dickens predict shift shirt " +
            "shiitake pitch button buttons died doctor weapon drink wine beer skill grape scrap scraper method night knight " +
            "count country county canal finale basement butter compass sixth six said god holidays health nutrition weight supplement " +
            "business customer invoice ladder window gutter 10 2025 3rd 1st").split(' ')
        assertEquals(emptyList(), fine.filter { CleanWords.isBad(it) })
        for (emoji in listOf("\uD83D\uDE00", "\u2764\uFE0F", "\uD83D\uDC4D")) assertFalse(CleanWords.isBad(emoji))
    }

    @Test fun `the next word file is clean and says common things`() {
        val bytes = File("src/main/assets/words/next_en.bin").readBytes()
        val textSize = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(8)
        val words = String(bytes, 20, textSize).split('\n').filter { it.isNotEmpty() }
        assertEquals(emptyList(), words.filter { CleanWords.isBad(it) && !CleanWords.isPersonal(it) && it.length > 1 })
        val next = NextWords(bytes)
        var context = NgramContext.BEGINNING_OF_SENTENCE
        assertEquals("I", next.after(context).first().first)
        for (word in listOf("How", "are")) context = context.getNextNgramContext(NgramContext.WordInfo(word))
        assertEquals("you", next.after(context).first().first)
        assertEquals(emptyList(), next.after(context.getNextNgramContext(NgramContext.WordInfo("zzyzx"))))
    }
}
