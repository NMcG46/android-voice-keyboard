// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.typed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypedTextsTest {
    private val typed = TypedTexts()
    private val long = "I will be there around six, save me a seat"

    private fun type(text: String) = text.indices.forEach { typed.see(text.take(it + 1)) }

    @Test fun `a cleared box gives its text back`() {
        typed.open("")
        type(long)
        assertEquals(long, typed.see(""))
        assertEquals(listOf(long), typed.texts)
    }

    @Test fun `text deleted bit by bit comes back whole`() {
        typed.open("")
        type(long)
        for (length in listOf(35, 24, 12, 3)) assertNull(typed.see(long.take(length)))
        assertEquals(long, typed.see(""))
        assertEquals(listOf(long), typed.texts)
    }

    @Test fun `every single delete still brings back all of it`() {
        typed.open("")
        type(long)
        var last: String? = null
        for (length in long.length - 1 downTo 0) last = typed.see(long.take(length))
        assertEquals(long, last)
        assertEquals(listOf(long), typed.texts)
    }

    @Test fun `a fixed slip does not come back`() {
        typed.open("")
        type("Helllo")
        typed.see("Hell")
        type("Hello there")
        assertEquals("Hello there", typed.see(""))
    }

    @Test fun `text written over a longer one is kept next to it`() {
        typed.open("")
        type(long)
        type("Something else now")
        typed.leave()
        assertEquals(listOf("Something else now", long), typed.texts)
    }

    @Test fun `half deleted and written anew keeps both`() {
        typed.open("")
        type(long)
        for (length in long.length - 1 downTo 7) typed.see(long.take(length))
        typed.see("I will come tomorrow")
        typed.leave()
        assertEquals(listOf("I will come tomorrow", long), typed.texts)
    }

    @Test fun `leaving a box keeps what is in it, but not what was only looked at`() {
        typed.open("A draft from before")
        typed.leave()
        assertEquals(emptyList(), typed.texts)
        typed.open("A draft from before")
        typed.see("A draft from before and more")
        typed.leave()
        assertEquals(listOf("A draft from before and more"), typed.texts)
    }

    @Test fun `a draft that is cleared after opening its box comes back`() {
        typed.open(long)
        assertEquals(long, typed.see(""))
    }

    @Test fun `going on with a text replaces its older version`() {
        typed.open("")
        type("See you soon")
        typed.leave()
        typed.open("See you soon")
        typed.see("See you soon, bring the cake")
        typed.leave()
        assertEquals(listOf("See you soon, bring the cake"), typed.texts)
    }

    @Test fun `only a text that was still in the box is left behind, not one that was sent`() {
        typed.open("")
        type(long)
        assertEquals(long, typed.leave())
        typed.open("")
        type("Sent already")
        typed.see("")
        assertEquals(null, typed.leave())
        typed.open("Nobody touched this")
        assertEquals(null, typed.leave())
    }

    @Test fun `a text that is replaced by its translation stays`() {
        typed.open("")
        type(long)
        typed.replaced(long)
        typed.see("Nos vemos a las seis")
        typed.leave()
        assertEquals(listOf("Nos vemos a las seis", long), typed.texts)
    }

    @Test fun `only the last five stay`() {
        for (i in 1..7) {
            typed.open("")
            type("message ${"abcdefgh"[i]}")
            typed.see("")
        }
        assertEquals(TypedTexts.MOST, typed.texts.size)
        assertEquals("message h", typed.texts.first())
    }

    @Test fun `codes, numbers and a few letters are not kept`() {
        for (text in listOf("4821", "4111 1111 1111 1111", "ok", "   ", "a1b2 338812")) assertFalse(TypedTexts.isWorthKeeping(text), text)
        assertTrue(TypedTexts.isWorthKeeping("on my way"))
        assertTrue(TypedTexts.isWorthKeeping("Room 204 at 3:30 please"))
    }

    @Test fun `nothing stays after clearing, not even from the open box`() {
        typed.open("")
        type(long)
        typed.clear()
        typed.leave()
        assertEquals(emptyList(), typed.texts)
    }

    @Test fun `a sent message is recognized on the screen`() {
        assertTrue(TypedTexts.isShown("See you at 6!\nBring cake", "Mom\nOnline\nSee you at 6!  Bring cake\n12:04"))
        assertFalse(TypedTexts.isShown("See you at 6!", "Mom\nOnline\nType a message"))
    }
}
