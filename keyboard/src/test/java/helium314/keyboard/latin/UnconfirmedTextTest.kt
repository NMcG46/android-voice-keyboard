// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Letters typed while an app restarts its text box must not be lost, and nothing may be written twice. */
class UnconfirmedTextTest {
    private val sent = UnconfirmedText()
    private var text = ""

    private fun edit(new: String) {
        sent.beforeEdit(text, text.length)
        text = new
        sent.afterEdit(text, text.length, 1000)
    }

    /** The box after the restart had [actual]: what it has once the missing part was sent again. */
    private fun restart(actual: String, now: Long = 1100): String? = sent.missing(actual, now)?.let { actual.dropLast(it.delete) + it.insert }

    @Test fun `letters after the one that restarted the box are sent again`() {
        for (new in listOf("h", "he", "hel", "hell", "hello")) edit(new)
        assertEquals("hello", restart("h"))
    }

    @Test fun `a corrected word and a space are sent again, a backspace is not`() {
        text = "say "
        for (new in listOf("say h", "say he", "say hel", "say helo", "say hello ")) edit(new)
        assertEquals("say hello ", restart("say helo"))
        sent.clear()
        edit("say hello")
        edit("say hell")
        assertNull(restart("say hello"))
    }

    @Test fun `nothing is written twice when all of it arrived`() {
        for (new in listOf("h", "he", "hel")) edit(new)
        assertNull(restart("hel"))
        assertNull(restart("h"))
    }

    @Test fun `a sent message does not come back into the emptied box`() {
        for (new in listOf("o", "ok", "ok ")) edit(new)
        assertNull(restart(""))
        assertNull(sent.missing(null, 1100))
    }

    @Test fun `text the app wrote itself stays`() {
        for (new in listOf("@", "@a", "@an")) edit(new)
        assertNull(restart("Anna "))
    }

    @Test fun `what the app confirmed and took away later stays away`() {
        for (new in listOf("h", "he", "hel")) edit(new)
        sent.confirm(3)
        assertNull(restart("he"))
        sent.clear()
        for (new in listOf("help", "help ")) edit(new)
        sent.confirm(4)
        assertEquals("help ", restart("help"))
    }

    @Test fun `old letters do not come back`() {
        for (new in listOf("h", "he")) edit(new)
        assertNull(restart("h", 10_000))
    }

    @Test fun `an app that takes a letter out is not asked forever`() {
        text = "ab"
        edit("ab1")
        assertEquals("ab1", restart("ab"))
        assertEquals("ab1", restart("ab"))
        assertNull(restart("ab"))
        text = "ab"
        edit("abc")
        assertEquals("abc", restart("ab"))
    }

    @Test fun `nothing is deleted after the keyboard lost track of the text`() {
        for (new in listOf("Hello", "Hello ther ")) edit(new)
        text = "" // the app did not answer in time
        edit("H")
        assertNull(restart("Hello ther "))

        sent.clear()
        text = "Hello"
        sent.beforeEdit(text, 5)
        sent.reloaded("", 5) // the same in the middle of an edit
        sent.afterEdit("H", 6, 1000)
        assertNull(restart("Hello"))

        text = "Hello"
        sent.beforeEdit(text, 5)
        sent.afterEdit("w", 6, 1000) // it only knows the end of the text now
        assertEquals("Hellow", restart("Hello"))
    }

    @Test fun `typing on after a restart keeps the row`() {
        for (new in listOf("h", "he")) edit(new)
        assertEquals("he", restart("h"))
        sent.reloaded("he", 2)
        edit("hel")
        assertEquals("hel", restart("he"))
    }

    @Test fun `long texts and emoji`() {
        val long = "0123456789".repeat(50)
        text = long
        edit("$long\uD83D\uDE00")
        edit("$long\uD83D\uDE01!")
        assertEquals("$long\uD83D\uDE01!", restart("$long\uD83D\uDE00"))
        sent.clear()
        text = long
        edit(long + "a")
        edit(long + "a" + "word ".repeat(10))
        assertEquals(long + "a" + "word ".repeat(10), restart(long + "a"))
    }
}
