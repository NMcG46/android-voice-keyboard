// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.memory

import helium314.keyboard.latin.suggestions.CleanWords
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class OldChatsTest {
    private fun read(name: String, text: String) = OldChats().apply { read(name, text.byteInputStream()) }
    private fun OldChats.words(who: String) = people.getValue(who).words.words

    private val androidChat = """
        1/15/24, 10:30 AM - Messages and calls are end-to-end encrypted. Tap to learn more.
        1/15/24, 10:31 AM - Sam Doe: Morning Zorblax
        how are things: good?
        1/15/24, 10:32${'\u202F'}AM - Kim: secretword
        1/15/24, 10:33 AM - Sam Doe: <Media omitted>
        1/15/24, 10:34 AM - Kim left
        still kim
        1/15/24, 10:35 AM - Sam Doe: This message was deleted
        1/15/24, 10:36 AM - Sam Doe: later <This message was edited>
    """.trimIndent()

    @Test fun `WhatsApp chats of Android and iPhone in several date styles`() {
        val chats = read("chat.txt", androidChat)
        assertEquals(setOf("Sam Doe", "Kim"), chats.people.keys)
        assertEquals(mapOf("Morning" to 1, "Zorblax" to 1, "how" to 1, "are" to 1, "things" to 1, "good" to 1, "later" to 1), chats.words("Sam Doe"))
        assertEquals(setOf("secretword"), chats.words("Kim").keys)
        for (line in listOf("[1/15/24, 10:30:45\u202FAM] Sam: hello", "\u200E[15.01.24, 10:30:45] Sam: hello", "26.10.2025, 20:40 - Sam: hello",
            "15/01/2024, 10:30 - Sam: hello", "2024-01-15, 10:30 - Sam: hello", "1/15/24, 10:30 p.m. - Sam: hello"))
            assertEquals(mapOf("hello" to 1), read("x.txt", line).words("Sam"), line)
    }

    @Test fun `a Messenger download, with its broken accents`() {
        val json = """{"participants":[{"name":"Zo\u00c3\u00ab"},{"name":"Kim"}],"messages":[
            {"sender_name":"Zo\u00c3\u00ab","timestamp_ms":1,"content":"caf\u00c3\u00a9 today","reactions":[{"reaction":"x","actor":"Kim"}]},
            {"sender_name":"Kim","photos":[{"uri":"a.jpg"}]},
            {"sender_name":"Kim","content":"Kim sent an attachment."},
            {"sender_name":"Kim","content":"Reacted \u00e2\u009d\u00a4 to your message "}],"title":"Kim"}"""
        val chats = read("message_1.json", json)
        assertEquals(setOf("Zoë"), chats.people.keys)
        assertEquals(setOf("café", "today"), chats.words("Zoë").keys)
        val other = read("a.json", """{"participants":["Ann","Kim"],"messages":[{"isUnsent":false,"senderName":"Ann","text":"it’s fine"}]}""")
        assertEquals(setOf("it's", "fine"), other.words("Ann").keys)
        assertTrue(read("message_1.html", "<html><body>hi</body></html>").sawWebPages)
    }

    @Test fun `a whole download as zip, where the owner is in every chat`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
            fun chat(vararg names: String) = names.joinToString(",", """{"messages":[""", "]}") { """{"sender_name":"$it","content":"hello"}""" }
            put("messages/a/message_1.json", chat("Kim", "Sam", "Kim"))
            put("messages/a/photos/1.jpg", "1/15/24, 10:30 - Nobody: hello")
            put("messages/broken.json", """{"messages":[{"sender_name":""")
            put("messages/b/message_1.json", chat("Sam", "Lee"))
        }
        val chats = OldChats().apply { read("facebook.ZIP", out.toByteArray().inputStream()) }
        assertEquals(mapOf("Kim" to 1, "Sam" to 2, "Lee" to 1), chats.people.mapValues { it.value.chats })
    }

    @Test fun `only sent text messages, past big pictures`() {
        val xml = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><!--File Created By <sms type="2" body="nope"/> app -->
            <smses count="4"><sms protocol="0" address="1" type="1" body="theirs" /><sms address="1" type="2" body="Mine &amp; yours &#55357;&#56832; it&apos;s > ok" />
            <mms msg_box="2"><parts><part ct="image/jpeg" data="${"A".repeat(300_000)}" text="null"/><part ct="text/plain" text="pictured"/></parts></mms>
            <mms msg_box="1"><parts><part ct="text/plain" text="theirs"/></parts></mms></smses>"""
        val chats = read("sms-20260101.xml", xml)
        assertEquals(setOf("Mine", "yours", "it's", "ok", "pictured"), chats.words(OldChats.ME).keys)
    }

    @Test fun `the list of words from SwiftKey`() {
        val chats = read("vocabulary.txt", "\uFEFFWords SwiftKey learned from you:\n\nZorblax\nblip-blop\n12345\nme@example.com\n@handle\nit’s\n")
        assertEquals(setOf("Zorblax", "blip-blop", "it's"), chats.learnedWords.toSet())
        assertTrue(chats.people.isEmpty())
    }

    @Test fun `addresses, codes and handles are not words`() {
        val counts = WordCounts().apply { add("see https://example.com/abc?token=xyz or mail kim@example.com, code AB12CD, @someone example.org/me now") }
        assertEquals(setOf("see", "or", "mail", "code", "now"), counts.words.keys)
        assertFalse(counts.phrases.keys.any { "code now" in it || "see or" in it })
    }

    @Test fun `phrases stop at the end of a sentence and at what is not a word`() {
        val counts = WordCounts().apply { add("Hi there. (so good), yes!no 5pm ok\nbye") }
        assertEquals(setOf(" Hi", " Hi there", "Hi there", " so", " so good", "so good", " no", " bye"), counts.phrases.keys)
        assertEquals(setOf("Hi", "so", "no", "bye"), counts.firsts.keys)
    }

    private val known = setOf("the", "hello", "Monday", "don't", "I'm", "meet", "with", "see", "you", "I", "kill")
    private fun lesson(vararg texts: String, elsewhere: Set<String> = emptySet()) =
        ChatLesson.plan(WordCounts().apply { texts.forEach(::add) }, elsewhere) { it in known }

    @Test fun `new words need to be used a few times, and typos stay out`() {
        val lesson = lesson("meet Zorblax", "meet Zorblax", "Zorblax meet", "blipblop", "blipblop", "dont", "dont", "dont", "sooooo", "sooooo", "sooooo", "shit shit shit")
        assertEquals(setOf("Zorblax", "meet"), lesson.words.keys)
        assertEquals(emptyMap(), lesson.phrases) // only twice
    }

    @Test fun `capitals that a sentence starts with are not learned`() {
        val lesson = lesson("Hello monday", "Hello monday", "Wobble", "Wobble", "Wobble", "HELLO")
        assertEquals(setOf("hello", "Monday", "wobble"), lesson.words.keys)
    }

    @Test fun `phrases are learned, but never bad ones`() {
        val lesson = lesson(*Array(4) { "see you with Zorblax. kill you" })
        assertTrue(lesson.phrases.keys.containsAll(listOf(listOf("see", "you"), listOf("you", "with", "Zorblax"), listOf("", "see"), listOf("", "see", "you"))))
        assertFalse(lesson.phrases.keys.any { "kill" in it })
        assertTrue(lesson.words.values.all { it in 2..9 })
    }

    @Test fun `no bad word gets in, however often it was written`() {
        for (known in listOf(true, false)) {
            val counts = WordCounts().apply { CleanWords.all.forEach { word -> repeat(5) { add("$word. ${word.uppercase()}. see $word") } } }
            val lesson = ChatLesson.plan(counts, CleanWords.all) { known }
            assertEquals(emptyList(), (lesson.words.keys + lesson.phrases.keys.flatten()).filter { CleanWords.isBad(it) })
            assertTrue(lesson.phrases.keys.none { CleanWords.isBad(it.joinToString(" ")) })
        }
    }

    @Test fun `whole messages, passwords and codes are not kept`() {
        val lesson = lesson(*Array(5) { "password: Tr0ub4dor&3 my code is 482913 and it's kd-7xq2" }, "password: correcthorse", "a long secret message nobody should keep")
        assertEquals(setOf("password", "my", "code", "is", "and", "it's"), lesson.words.keys)
        assertTrue(lesson.phrases.keys.all { it.size <= 3 })
    }

    @Test fun `words of another keyboard, without its typos`() {
        assertEquals(setOf("Zorblax", "wobbly"), lesson(elsewhere = setOf("Zorblax", "wobbly", "helo", "ehllo", "Hello", "im", "dont", "shit")).words.keys)
    }
}
