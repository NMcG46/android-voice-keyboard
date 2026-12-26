// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.utils.SuggestionResults
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class ConversationTest {
    private val known = setOf("dinner", "diner", "with", "tonight", "the", "salmon", "salon", "bring", "pretty", "teh1", "is", "coming", "see", "you", "at", "reservation")
    private val chat = Talk.of("Priya Nair\nIs Kwame coming to dinner tonight?\nSee you at the salmon place\ncall 555-1234 or me@home.com\nBring the salmon")

    private fun results(vararg words: Pair<String, Int>) = SuggestionResults(18, false, false).apply {
        words.forEach { (word, score) -> add(SuggestedWordInfo(word, "", score, SuggestedWordInfo.KIND_CORRECTION, Dictionary.DICTIONARY_USER_TYPED, -1, -1)) }
    }

    private fun after(typed: String, before: String?, vararg words: Pair<String, Int>, talk: Talk = chat) =
        results(*words).also { talk.adjust(it, typed, before, Locale.ENGLISH) { w -> w in known } }.map { it.mWord }

    @Test fun `a close call goes to the word being talked about`() {
        assertEquals("salmon", after("salmn", null, "salon" to 1_500_000, "salmon" to 1_470_000).first())
        // but not when the other word fits what was typed much better
        assertEquals("salon", after("salon", null, "salon" to 1_900_000, "salmon" to 1_400_000).first())
    }

    @Test fun `names from the conversation are offered, and kept as typed`() {
        assertEquals(listOf("pretty", "Priya"), after("pri", null, "pretty" to 1_300_000))
        assertEquals("Kwame", after("Kwame", null, "same" to 1_700_000).first())
        assertEquals("Kwame", after("kwame", null, "same" to 1_700_000).first())
        assertEquals("Kwame", after("kwmae", null, "same" to 1_400_000).first())
    }

    @Test fun `a real word is never pushed aside by a name`() =
        assertEquals("pretty", after("pretty", null, "pretty" to 1_300_000, talk = Talk.of("Prettz\nhi Prettz")).first())

    @Test fun `someone else's single typo is not offered`() =
        assertFalse("dinenr" in after("dine", null, "diner" to 1_300_000, talk = Talk.of("want some dinenr later")))

    @Test fun `next word follows what was said`() {
        val next = after("", "the", "same" to 180, "salon" to 170)
        assertEquals("same", next.first())
        assertEquals("salmon", next[1])
        // once can be chance, or a button's label
        assertFalse("reservation" in after("", "the", "same" to 180, talk = Talk.of("See the reservation")))
    }

    @Test fun `words of the chat go on from what is typed`() {
        assertEquals(listOf("salmon"), chat.goingOn("sa") { it in known })
        assertEquals(listOf("Priya"), chat.goingOn("pri") { it in known })
        // buttons are not said by anyone, and a word nobody knows may be a typo
        assertEquals(emptyList(), Talk.of("Send message\nsome mesage").goingOn("me") { it == "message" })
    }

    @Test fun `numbers, addresses and an empty screen give nothing`() {
        assertFalse(after("hom", null).any { it.contains("home") })
        assertTrue(Talk.of("12:30\n555-1234").isEmpty)
        assertEquals(listOf("salon"), after("salo", null, "salon" to 1, talk = Talk.NONE))
    }

    @Test fun `fixed corrections keep the highest score`() =
        assertEquals(Int.MAX_VALUE, results("salmon" to Int.MAX_VALUE).also { r -> chat.adjust(r, "salmo", null, Locale.ENGLISH) { it in known } }.first().mScore)

    @Test fun `slips are one letter`() {
        assertTrue(Talk.isSlip("kwmae", "kwame"))
        assertTrue(Talk.isSlip("kwqme", "kwame"))
        assertTrue(Talk.isSlip("kwme", "kwame"))
        assertTrue(Talk.isSlip("kwaame", "kwame"))
        assertFalse(Talk.isSlip("kwam", "kwame")) // still typing
        assertFalse(Talk.isSlip("swame", "kwame"))
        assertFalse(Talk.isSlip("kwoms", "kwame"))
    }

    @Test fun `a long screen is read quickly`() {
        val text = (1..600).joinToString("\n") { "Word$it said something about plan number and Priya agreed" }.takeLast(4000)
        Talk.of(text)
        val start = System.nanoTime()
        repeat(20) { Talk.of(text) }
        assertTrue((System.nanoTime() - start) / 20 < 50_000_000)
    }
}
