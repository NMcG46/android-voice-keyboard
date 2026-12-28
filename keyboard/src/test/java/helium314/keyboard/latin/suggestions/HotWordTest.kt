// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HotWordTest {
    @Test fun `hot is only offered when the letters say so`() {
        for (typed in listOf("got", "not", "hit", "jot", "g", "")) assertTrue(HotWord.isWildGuess(typed, true, "hot"), typed)
        for (typed in listOf("ho", "Ho", "hot")) assertFalse(HotWord.isWildGuess(typed, true, "hot"), typed)
        assertFalse(HotWord.isWildGuess("hpt", false, "hot"))
        assertFalse(HotWord.isWildGuess("got", true, "for"))
    }

    @Test fun `no people after hot unless they are typed`() {
        assertTrue(HotWord.isBadNext("Hot", "guys"))
        assertFalse(HotWord.isBadNext("hot", "water"))
        assertFalse(HotWord.isBadNext("some", "guys"))
        assertFalse(HotWord.isBadNext(null, "guys"))
    }

    @Test fun `a slip for got is got`() {
        for (before in listOf("I", "we", "I've", "I\u2019ve")) assertTrue(HotWord.meansGot(before, "hot"), before)
        for (before in listOf("is", "the", "have", "so", null)) assertFalse(HotWord.meansGot(before, "hot"), before)
        assertFalse(HotWord.meansGot("I", "HOT"))
        assertTrue(HotWord.swipeMeansGot("I", false))
        assertTrue(HotWord.swipeMeansGot("have", true))
        assertFalse(HotWord.swipeMeansGot("have", false))
        assertFalse(HotWord.swipeMeansGot("the", true))
    }
}
