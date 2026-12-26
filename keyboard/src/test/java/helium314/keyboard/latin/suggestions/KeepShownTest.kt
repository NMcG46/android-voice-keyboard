// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.dictionary.Dictionary
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeepShownTest {
    private val common = mapOf("home" to 200, "go" to 210, "up" to 210, "hp" to 90, "how" to 205, "hope" to 170, "horse" to 150, "homes" to 125)
    private val dict = object : Dictionary.PhonyDictionary(TYPE_MAIN, Locale.US) {
        override fun getFrequency(word: String) = common[word.lowercase()] ?: 80
    }
    private val context = NgramContext(NgramContext.WordInfo("get"))
    private val keep = KeepShown()

    private fun infos(vararg words: String) = words.map { SuggestedWordInfo(it, "", 1, SuggestedWordInfo.KIND_COMPLETION, dict, -1, -1) }.toMutableList()

    private fun type(typed: String, vararg found: String, expected: List<String> = emptyList(), talked: List<String> = emptyList(),
                     fixed: Int = 0, isWord: Boolean = false) = infos(*found).also {
        keep.apply(typed, isWord, context, infos(*expected.toTypedArray()), infos(*talked.toTypedArray()), it, fixed)
    }.map { it.mWord }

    @Test fun `what was expected stays with the first letter`() =
        assertEquals(listOf("home", "how", "he"), type("h", "how", "he", "have", expected = listOf("up", "home")).take(3))

    @Test fun `a word stays after a wrong letter`() {
        type("ho", "how", "home", "hope")
        assertTrue("home" in type("hon", "hone", "honk", "Hon").take(3))
    }

    @Test fun `what will be corrected keeps its place`() =
        assertEquals("the", type("h", "the", "he", expected = listOf("home"), fixed = 1).first())

    @Test fun `a real word does not bring others back`() {
        type("ho", "how", "home", "hope")
        assertEquals(listOf("hone", "honk"), type("hon", "hone", "honk", isWord = true))
    }

    @Test fun `a word of the chat gets one place and keeps it`() {
        assertEquals(listOf("how", "home", "horrid"), type("h", "how", "home", "hope", talked = listOf("horrid", "horrible")).take(3))
        assertEquals("horrid", type("ho", "how", "home", "hope", talked = listOf("horrid"))[1])
    }

    @Test fun slips() {
        for ((typed, word) in listOf("ho" to "home", "hp" to "home", "hme" to "home", "hoome" to "home", "ohme" to "home", "h" to "home"))
            assertTrue(KeepShown.fitsWithOneSlip(typed, word), typed)
        for ((typed, word) in listOf("xyme" to "home", "homely" to "home", "bat" to "home")) assertFalse(KeepShown.fitsWithOneSlip(typed, word), typed)
    }
}
