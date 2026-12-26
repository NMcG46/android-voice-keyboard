package com.kafkasl.phonewhisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaithfulTest {
    private fun ok(raw: String, clean: String, names: List<String> = emptyList(), context: String = "") =
        assertTrue("$raw -> $clean adds ${Faithful.added(raw, clean, names, context)}", Faithful.isFaithful(raw, clean, names, context))
    private fun bad(raw: String, clean: String, names: List<String> = emptyList(), context: String = "") =
        assertFalse("$raw -> $clean", Faithful.isFaithful(raw, clean, names, context))

    @Test fun `a long message is never cut short, even after a change of mind`() {
        val raw = "no wait actually " + (1..40).joinToString(" ") { "thing$it" }
        assertFalse(Faithful.isFaithful(raw, "thing1 thing2 thing3"))
        assertTrue(Faithful.isFaithful(raw, (1..40).joinToString(" ") { "thing$it" }))
    }

    @Test fun `what was heard is never lost`() {
        assertEquals("a b c d e f g h", Heard.whole("a b c", "a b c d e f g h"))
        assertEquals("See you on Thursday.", Heard.whole("See you on Thursday.", "um see you on thursday"))
        assertEquals("one two three four five six", Heard.whole("", "one two three four five six"))
        assertEquals("one two three four five six", Heard.whole("banana", "one two three four five six"))
        assertEquals("Hello.", Heard.whole("Hello.", ""))
    }

    @Test fun `ordinary cleanup is accepted`() {
        ok("um so let's meet tuesday actually thursday", "Let's meet Thursday.")
        ok("im gonna be there at five thirty", "I'm going to be there at 5:30.")
        ok("he go to the store every day and buy milk", "He goes to the store every day and buys milk.")
        ok("i will see you their", "I will see you there.")
        ok("the web site is down", "The website is down.")
        ok("it cost twenty five dollars", "It cost $25.")
        ok("can you send me invoice", "Can you send me the invoice?")
        ok("scratch that um hello there my friend how are you doing today okay call me", "Call me.")
    }

    @Test fun `invented words are refused`() {
        bad("what time is the meeting", "The meeting is at 3 PM.")
        bad("see you thursday", "See you Thursday. Let me know if you have any questions!")
        bad("tell sam i'm running late", "Hi Sam, I'm running late. Sorry about that.")
        bad("okay sounds good", "Okay, sounds good, talk soon.")
        bad("the job at the house went well and we finished the whole roof before the rain came in", "The job went well.")
    }

    @Test fun `names and context only replace a word that sounds like them`() {
        ok("i talked to mick gilroy", "I talked to McGilroy.", names = listOf("McGilroy"))
        ok("ask jon about the quote", "Ask Joan about the quote.", context = "Joan sent the quote")
        ok("meet at the acne store", "Meet at the Acme store.", names = listOf("Acme"))
        bad("see you tomorrow", "See you tomorrow at Acme.", names = listOf("Acme"))
        bad("see you tomorrow", "See you tomorrow, Joan.", context = "Joan sent the quote")
    }

    @Test fun `recent words stay with their app and fade`() {
        RecentWords.add("a", "one", now = 0); RecentWords.add("b", "two", now = 1000)
        assertEquals(listOf("one"), RecentWords.of("a", now = 2000))
        assertEquals(emptyList<String>(), RecentWords.of("a", now = 700_000))
    }
}
