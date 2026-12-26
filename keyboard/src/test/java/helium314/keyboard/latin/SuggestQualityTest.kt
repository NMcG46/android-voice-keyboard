// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.suggestions.CleanWords
import helium314.keyboard.latin.utils.ScriptUtils
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The suggestions as they come out on the phone: real engine, real dictionary. Skipped without the engine, see tools/words/engine.sh. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class])
class SuggestQualityTest {
    private lateinit var ime: LatinIME
    private lateinit var facilitator: DictionaryFacilitatorImpl
    private lateinit var suggest: Suggest
    private lateinit var keyboard: Keyboard

    @BeforeTest fun setUp() {
        assumeTrue(System.getProperty("java.library.path").orEmpty().split(':').any { File(it, "libjni_latinime.so").exists() })
        ime = Robolectric.setupService(LatinIME::class.java)
        val editor = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        keyboard = KeyboardLayoutSet.Builder(ime, editor).setKeyboardGeometry(1080, 700)
            .setSubtype(RichInputMethodManager.getInstance().currentSubtype)
            .build().getKeyboard(KeyboardId.ELEMENT_ALPHABET)
        facilitator = DictionaryFacilitatorImpl()
        facilitator.resetDictionaries(ime, Locale.US, false, true, true, "", null)
        facilitator.waitForLoadingMainDictionaries(30, TimeUnit.SECONDS)
        // Java loads an engine for one class loader only, so next to other tests it may be missing
        assertTrue(facilitator.isValidSpellingWord("tomorrow"), "no engine: run this test by itself, see tools/words/engine.sh")
        suggest = Suggest(facilitator).apply { setAutoCorrectionThreshold(0.067f) }
    }

    @AfterTest fun tearDown() {
        if (::facilitator.isInitialized) facilitator.closeDictionaries()
    }

    private fun context(before: String): NgramContext {
        var context = NgramContext.BEGINNING_OF_SENTENCE
        before.split(' ').filter { it.isNotEmpty() }.forEach { context = context.getNextNgramContext(NgramContext.WordInfo(it)) }
        return context
    }

    private fun look(before: String, typed: String = ""): SuggestedWords {
        val codes = StringUtils.toCodePointArray(typed)
        val composer = WordComposer()
        if (typed.isNotEmpty()) composer.setComposingWord(codes, keyboard.getCoordinates(codes), false)
        return suggest.getSuggestedWords(composer, context(before), keyboard, SettingsValuesForSuggestion(true, false, "fallback"),
            true, SuggestedWords.INPUT_STYLE_TYPING, 0)
    }

    /** What the keyboard offers, without the typed word itself */
    private fun offers(before: String, typed: String = ""): List<String> {
        val words = look(before, typed)
        return (0 until words.size()).map { words.getWord(it) }.drop(if (typed.isEmpty()) 0 else 1).filter { it != typed }
    }

    private fun corrected(before: String, typed: String): String {
        val words = look(before, typed)
        return if (words.mWillAutoCorrect) words.getWord(SuggestedWords.INDEX_OF_AUTO_CORRECTION) else typed
    }

    private fun write(sentence: String) {
        suggest.clearNextWordSuggestionsCache()
        var before = NgramContext.BEGINNING_OF_SENTENCE
        sentence.split(' ').forEach {
            facilitator.addToUserHistory(it, false, before, System.currentTimeMillis() / 1000, true)
            before = before.getNextNgramContext(NgramContext.WordInfo(it))
        }
        facilitator.forEachWord("history") { _, _ -> } // waits until it is written
    }

    @Test fun `next words are the ones people use`() {
        assertEquals("I", offers("").first())
        for ((before, next) in listOf("how are" to "you", "thank you" to "so", "let me" to "know", "see you" to "again",
            "good" to "luck", "want to" to "do", "looking forward to" to "it", "happy" to "birthday", "do you want" to "to", "I will" to "be"))
            assertEquals(next, offers(before).first(), before)
    }

    @Test fun `common words come first while typing`() {
        for ((typed, word) in listOf("th" to "the", "wh" to "what", "acc" to "account", "sch" to "school", "app" to "appreciate",
            "sup" to "support", "pro" to "problem", "cus" to "customers", "tom" to "tomorrow", "hea" to "hear"))
            assertTrue(word in offers("", typed).take(3), "$typed: ${offers("", typed)}")
    }

    @Test fun `mistakes are corrected and real words stay`() {
        for ((typed, word) in listOf("teh" to "the", "recieve" to "receive", "definately" to "definitely", "tommorow" to "tomorrow",
            "wprk" to "work", "dont" to "don't", "adn" to "and", "whta" to "what", "helo" to "hello"))
            assertEquals(word, corrected("", typed))
        for (typed in listOf("nut", "dog", "mat", "cat", "gonna", "del", "bus", "hell", "damn", "bot", "dame"))
            assertEquals(typed, corrected("", typed))
        assertFalse(offers("", "definately").any { ' ' in it })
    }

    @Test fun `it learns new words and phrases by the third time`() {
        assertFalse("zorblax" in offers("", "zor"))
        repeat(2) { write("I need more nutrizon"); write("call zorblax"); write("ask the upholsterer") }
        assertEquals("upholsterer", offers("ask the").first())
        assertEquals("zorblax", offers("", "zor").first())
        assertTrue("nutrizon" in offers("I need", "nut").take(2))
        write("I need more nutrizon")
        assertEquals("nutrizon", offers("I need more").first())
    }

    @Test fun `a phrase written once does not push common ones aside`() {
        write("ask the electrician")
        assertFalse("electrician" in offers("ask the").take(3))
    }

    @Test fun `it learns from dictation too`() {
        val field = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        Settings.getInstance().loadSettings(ime, Locale.US, InputAttributes(field, false, ime.packageName), ScriptUtils.SCRIPT_LATIN)
        val logic = InputLogic(ime, ime, facilitator)
        repeat(3) { logic.learnDictated(Settings.getValues(), "Send it to Quibblestone. What a shitshow!") }
        facilitator.forEachWord("history") { _, _ -> }
        suggest.clearNextWordSuggestionsCache()
        assertEquals("Quibblestone", offers("send it to").first())
        assertEquals("Quibblestone", offers("send it to", "Quib").first())
        assertFalse(offers("what a").any { CleanWords.isBad(it) })
    }

    @Test fun `bad words are not learned`() {
        repeat(4) { write("you are fucking stupid"); write("what a shitshow") }
        for (it in offers("you are") + offers("you are", "fuck") + offers("what a") + offers("what a", "shits") + offers("", "stup"))
            assertFalse(CleanWords.isBad(it), it)
    }

    /** Every blocked word, typed whole and without its end, after nothing and in a sentence */
    @Test fun `nothing bad ever comes out`() {
        val bad = CleanWords.all.filter { word -> word.all { it in 'a'..'z' } }
        assertTrue(bad.size > 2000)
        for ((i, word) in bad.withIndex()) {
            for (typed in setOf(word, word.dropLast(1), word.dropLast(2)).filter { it.length > 1 }) {
                val before = SENTENCES[i % SENTENCES.size]
                val words = look(before, typed)
                for (n in 1 until words.size()) {
                    val offered = words.getWord(n)
                    // the typed word itself is only shown to keep it as it is
                    if (offered != typed) assertFalse(CleanWords.isBad(offered), "$typed: $offered")
                }
                val final = corrected(before, typed)
                assertTrue(final == typed || !CleanWords.isBad(final), "$typed became $final")
            }
            offers(word).forEach { assertFalse(CleanWords.isBad(it) || CleanWords.isBadAfter(word, it), "$word $it") }
        }
    }

    private companion object {
        val SENTENCES = listOf("", "you are a", "I want to", "what the", "kill", "go")
    }
}
