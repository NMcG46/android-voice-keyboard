package com.kafkasl.phonewhisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LiveTyperTest {
    private class Box(var text: String, var from: Int = text.length, var to: Int = from) : TextBox {
        var readable = true
        var accepts = true
        var writes = 0
        override fun read() = if (readable) TextBox.Content(text, from, to) else null
        override fun write(text: String, cursor: Int): Boolean {
            if (!accepts) return false
            this.text = text; from = cursor; to = cursor; writes++
            return true
        }
    }

    @Test fun `words grow in place and end as the cleaned text`() {
        val box = Box("")
        val t = LiveTyper(box)
        t.update("um"); t.update("um see you"); t.update("um see you Tuesday no Thursday")
        assertEquals("um see you Tuesday no Thursday", box.text)
        assertEquals(LiveTyper.Result.DONE, t.finish("See you Thursday."))
        assertEquals("See you Thursday.", box.text)
    }

    @Test fun `text around the cursor stays and selected text is replaced`() {
        val box = Box("Hi Sam, OLD thanks", 8, 11)
        val t = LiveTyper(box)
        t.update("see you")
        assertEquals("Hi Sam, see you thanks", box.text)
        t.finish("See you Thursday,")
        assertEquals("Hi Sam, See you Thursday, thanks", box.text)
        assertEquals(25, box.from)
    }

    @Test fun `cancel puts the box back`() {
        val box = Box("Hi", 2)
        val t = LiveTyper(box)
        t.update("there")
        assertEquals("Hi there", box.text)
        t.cancel()
        assertEquals("Hi", box.text)
    }

    @Test fun `typing during dictation wins`() {
        val box = Box("")
        var now = 0L
        val t = LiveTyper(box) { now }
        t.update("see you")
        box.text = "see you!!"
        t.update("see you soon")
        now = 1300
        t.update("see you soon")
        assertEquals("see you!!", box.text)
        assertFalse(t.isTyping)
        assertEquals(LiveTyper.Result.DONE, t.finish("See you soon."))
        assertEquals("See you soon.!!", box.text)
    }

    @Test fun `a sent or rewritten message is left alone`() {
        val box = Box("")
        var now = 0L
        val t = LiveTyper(box) { now }
        t.update("see you")
        now = 2000
        box.text = ""
        assertEquals(LiveTyper.Result.BOX_CHANGED, t.finish("See you."))
        assertEquals("", box.text)
    }

    @Test fun `a box that applies changes late is still ours`() {
        val box = Box("")
        val t = LiveTyper(box)
        t.update("one"); t.update("one two")
        box.text = "one"
        t.update("one two three")
        assertEquals("one two three", box.text)
    }

    @Test fun `a slow box pauses the words without ending them`() {
        val box = Box("")
        var now = 0L
        val t = LiveTyper(box) { now }
        t.update("one"); now = 100; t.update("one two"); now = 200; t.update("one two three")
        box.text = "one"; now = 900
        t.update("one two three four")
        assertEquals("one two three four", box.text)
        box.readable = false; now = 1000
        t.update("one two three four five")
        assertFalse(t.hasStopped)
        box.readable = true; now = 1100
        t.update("one two three four five")
        assertEquals("one two three four five", box.text)
    }

    @Test fun `an unreadable or stubborn box falls back to pasting`() {
        val hidden = Box("secret").apply { readable = false }
        val a = LiveTyper(hidden)
        a.update("hello")
        assertEquals(0, hidden.writes)
        assertEquals(LiveTyper.Result.NOTHING_TYPED, a.finish("Hello"))
        val stubborn = Box("x").apply { accepts = false }
        val b = LiveTyper(stubborn)
        b.update("hello")
        assertEquals(LiveTyper.Result.NOTHING_TYPED, b.finish("Hello"))
        assertEquals("x", stubborn.text)
    }
}
