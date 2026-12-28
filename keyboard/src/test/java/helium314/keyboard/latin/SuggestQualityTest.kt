// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.android.inputmethod.latin.BinaryDictionary
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.memory.ChatLesson
import helium314.keyboard.latin.memory.WordCounts
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.suggestions.CleanWords
import helium314.keyboard.latin.suggestions.Conversation
import helium314.keyboard.latin.utils.DictionaryInfoUtils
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

    @Test fun `old chats give it a head start`() {
        assertFalse("Kelvorin" in offers("", "kelv"))
        val chat = WordCounts()
        repeat(6) { chat.add("I will call Kelvorin tomorrow") }
        repeat(6) { chat.add("see you at the wibblehouse") }
        ChatLesson.teach(ime, chat, setOf("Quabbert"))
        facilitator.forEachWord("history") { _, _ -> }
        suggest.clearNextWordSuggestionsCache()
        assertTrue("Kelvorin" in offers("I will call", "kelv").take(3), "${offers("I will call", "kelv")}")
        assertTrue("Kelvorin" in offers("I will call").take(3), "${offers("I will call")}")
        assertTrue("wibblehouse" in offers("at the", "wib").take(3), "${offers("at the", "wib")}")
        assertTrue("Quabbert" in offers("", "quab").take(3), "${offers("", "quab")}")
        assertEquals("the", corrected("", "teh"))
        assertEquals("you", offers("how are").first())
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

    @Test fun `some guys do not become hot guys`() {
        for (before in listOf("I have", "I got", "we have", "there are", ""))
            for (typed in listOf("some", "sone", "spme", "s", "so", "got", "gut", "not"))
                assertFalse("hot" in offers(before, typed) || corrected(before, typed) == "hot", "$before $typed: ${offers(before, typed)}")
        assertEquals("got", corrected("I", "hot"))
        for ((before, typed) in listOf("have" to "hot", "so" to "hot", "the" to "hot", "is" to "hpt")) assertEquals("hot", corrected(before, typed), before)
        repeat(4) { write("we have hot guys") }
        assertFalse(offers("we have hot").any { it == "guys" } || "hot" in offers("we have"))
        assertEquals("guys", corrected("hot", "guus"))
    }

    @Test fun `who someone is only comes from the person typing`() {
        for (typed in listOf("tran", "trans", "lesb", "bise", "homos", "ga", "gay", "lgb"))
            assertEquals(emptyList(), offers("I am", typed).filter { CleanWords.isPersonal(it) }, typed)
        for (word in listOf("gay", "trans", "lesbian", "lgbtq")) assertEquals(word, corrected("they are", word))
        assertTrue("transportation" in offers("", "transp"))
    }

    @Test fun `emojis are offered for whole words, never the rainbow or trans flag`() {
        val rainbowFlag = "\uD83C\uDFF3\uFE0F\u200D\uD83C\uDF08"
        val transFlag = "\uD83C\uDFF3\uFE0F\u200D\u26A7\uFE0F"
        val car = "\uD83D\uDE97"
        val bus = "\uD83D\uDE8C"
        // like the emoji dictionary people download, only smaller
        val file = File(DictionaryInfoUtils.getCacheDirectoryForLocale(Locale.US, ime)!!, "emoji_en.dict")
        BinaryDictionary(file.absolutePath, true, Locale.ENGLISH, "emoji", 403L, mapOf("dictionary" to "emoji:en", "locale" to "en", "version" to "1")).run {
            for ((word, emoji) in listOf("transgender" to rainbowFlag, "pride" to rainbowFlag, "trans" to transFlag, "transport" to bus, "car" to car))
                assertTrue(addUnigramEntry(word, 100, emoji, 14, false, false, false, 0))
            assertTrue(flush())
            close()
        }
        facilitator.closeDictionaries()
        facilitator = DictionaryFacilitatorImpl()
        facilitator.resetDictionaries(ime, Locale.US, false, true, true, "", null)
        facilitator.waitForLoadingMainDictionaries(30, TimeUnit.SECONDS)
        suggest = Suggest(facilitator).apply { setAutoCorrectionThreshold(0.067f) }
        assertTrue(car in offers("", "car") && car in offers("", "Car") && bus in offers("", "transport"), "${offers("", "car")}")
        for (typed in listOf("ca", "tran", "trans", "transp", "transgender", "prid", "pride"))
            assertEquals(emptyList(), offers("", typed).filter { helium314.keyboard.latin.common.isEmoji(it) }, typed)
        // still found by whoever looks for them
        val search = SingleDictionaryFacilitator(DictionaryFactory.getDictionary(file, Locale.US)!!)
        assertTrue(search.getSuggestionResults(ComposedData.createForWord("pride"), context(""), keyboard,
            SettingsValuesForSuggestion(false, false, "fallback"), 0, SuggestedWords.INPUT_STYLE_TYPING).any { it.mWord == rainbowFlag })
        search.closeDictionaries()
    }

    @Test fun `bad words are not learned`() {
        repeat(4) { write("you are fucking stupid"); write("what a shitshow") }
        for (it in offers("you are") + offers("you are", "fuck") + offers("what a") + offers("what a", "shits") + offers("", "stup"))
            assertFalse(CleanWords.isBad(it), it)
    }

    private enum class Slip { NONE, NEIGHBOR, MISSING, DOUBLE, SWAPPED }

    /** [word] with one mistake at [at], or null if it would not be one */
    private fun slip(word: String, at: Int, slip: Slip): String? = when (slip) {
        Slip.NONE -> word
        Slip.NEIGHBOR -> NEIGHBORS[word[at]]?.let { word.replaceRange(at, at + 1, it.toString()) }
        Slip.MISSING -> word.removeRange(at, at + 1)
        Slip.DOUBLE -> word.substring(0, at) + word[at] + word.substring(at)
        Slip.SWAPPED -> if (at + 1 >= word.length || word[at] == word[at + 1]) null
            else word.substring(0, at) + word[at + 1] + word[at] + word.substring(at + 2)
    }

    private class Kept(val shown: Int, val steps: Int, val lost: List<String>, val hadBefore: Int)

    /** Types [SAID] letter by letter. A word is lost if it was among the first three and is not after one more letter. */
    private fun typeAll(slip: Slip): Kept {
        var shown = 0; var steps = 0; var hadBefore = 0
        val lost = ArrayList<String>()
        for (sentence in SAID) {
            val words = sentence.split(' ')
            for ((i, word) in words.withIndex()) {
                if (word.length < 4) continue
                val before = words.take(i).joinToString(" ")
                val typed = slip(word, 1 + (i + word.length) % (word.length - 2), slip) ?: continue
                var had = word in offers(before).take(3)
                for (n in 1..typed.length) {
                    val now = typed.take(n)
                    if (now == word) break
                    val top = offers(before, now).take(3)
                    val has = top.any { it.equals(word, true) }
                    steps++
                    if (has) shown++
                    if (had) { hadBefore++; if (!has) lost += "$before [$now] $word: $top" }
                    had = has
                }
            }
        }
        return Kept(shown, steps, lost, hadBefore)
    }

    private fun see(screen: String) {
        Conversation.forget()
        Conversation.reader = { _, done -> done(screen) }
        Conversation.follow("chat") {}
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        suggest.clearNextWordSuggestionsCache()
    }

    /** How often a word is among the first three after one, two and three letters */
    private fun answers(withChat: Boolean): List<Int> {
        val hits = IntArray(3)
        for ((screen, answer) in CHATS) {
            see(if (withChat) screen else "")
            val words = answer.split(' ')
            for ((i, word) in words.withIndex()) if (word.length > 3) for (n in 1..3)
                if (offers(words.take(i).joinToString(" "), word.take(n)).take(3).any { it.equals(word, true) }) hits[n - 1]++
        }
        see("")
        return hits.toList()
    }

    @Test fun `answers use the words of the chat`() {
        val all = CHATS.sumOf { (_, answer) -> answer.split(' ').count { it.length > 3 } }
        val (one, two, _) = answers(true)
        // 9 and 20 of 68 before words of the chat were offered on their own
        assertTrue(one >= all / 2 && two >= all * 6 / 10, "$one and $two of $all")
        // a chat about something else must not get in the way
        see(CHATS.joinToString("\n") { it.first })
        val kept = typeAll(Slip.NONE)
        see("")
        assertTrue(kept.shown > kept.steps * 7 / 10 && kept.lost.size < 5, "${kept.shown} of ${kept.steps}: ${kept.lost}")
    }

    @Test fun `a good suggestion stays while typing goes on`() {
        // how many percent of the words that were shown may disappear with the next letter; 6, 16, 18, 10 and 13 before
        for ((slip, allowed) in listOf(Slip.NONE to 1, Slip.NEIGHBOR to 8, Slip.MISSING to 8, Slip.DOUBLE to 4, Slip.SWAPPED to 6)) {
            val kept = typeAll(slip)
            println("KEEP $slip shown ${kept.shown} of ${kept.steps}, lost ${kept.lost.size} of ${kept.hadBefore}")
            assertTrue(kept.lost.size * 100 <= kept.hadBefore * allowed, "$slip ${kept.lost}")
        }
        assertTrue("birthday" in offers("happy", "b").take(2))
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
        val NEIGHBORS = mapOf('a' to 's', 'b' to 'v', 'c' to 'x', 'd' to 'f', 'e' to 'r', 'f' to 'g', 'g' to 'h', 'h' to 'j', 'i' to 'o',
            'j' to 'k', 'k' to 'l', 'l' to 'k', 'm' to 'n', 'n' to 'b', 'o' to 'p', 'p' to 'o', 'q' to 'w', 'r' to 't', 's' to 'd', 't' to 'y',
            'u' to 'i', 'v' to 'c', 'w' to 'e', 'x' to 'c', 'y' to 'u', 'z' to 'x')
        val CHATS = listOf(
            "Marcus Bell\nActive now\nhey did you get the quote for the gutters\nthe downspout on the garage is leaking too\nMessage" to
                "yes the quote for the gutters is done and I can fix the downspout by the garage",
            "Mom\nYour cousin Brianna is graduating in June\nthe ceremony starts at noon\nReply\nLike" to
                "tell Brianna congratulations I will be at the ceremony before noon",
            "Community group\nLost dog near Maple Street\nHe is a brown terrier with a red collar\n12 comments\nShare\nWrite a comment" to
                "I think I saw a terrier with a collar on Maple this morning",
            "Coach Ray\nPractice is cancelled because of the thunderstorm\ntournament is still on Saturday\nSeen" to
                "okay is the tournament cancelled if there is another thunderstorm on Saturday",
            "Dana\nthe realtor sent the inspection report\nthere is mold in the basement\nwe should negotiate the price" to
                "can the realtor negotiate the price after the inspection because of the basement",
            "Sam\nare you bringing the casserole or the brownies to the potluck\nI made lemonade" to
                "I will bring the brownies to the potluck and maybe a casserole",
            "Client\nThe invoice shows two sessions but we only had one\ncan you refund the difference" to
                "sorry about the invoice I will refund the difference for the second session",
            "Alex Romero\nmy flight lands in Denver at nine\nthe airline lost my luggage last time\nDelivered" to
                "I can get you from the airport in Denver hopefully the airline keeps your luggage",
            "Neighbors\nThe plumber said the water heater needs a new valve\nit might flood the laundry room" to
                "did the plumber replace the valve on the heater before the laundry room flooded",
            "Tess\nthe concert tickets go on sale at ten\nbalcony seats are cheaper\nLike\nReply" to
                "get two balcony tickets for the concert if they are cheaper")
        val SAID = listOf(
            "hey are you still coming over tonight", "let me know when you get home", "I will send you the address later",
            "can you pick up some milk on the way back", "thanks for helping me yesterday", "the meeting got moved to thursday morning",
            "sorry I missed your call I was driving", "what time does the store close today", "we should grab lunch sometime next week",
            "do you have a ladder I could borrow this weekend", "happy birthday hope you have an amazing day",
            "I just finished work and I am heading home", "did you hear back from the customer about the invoice",
            "please call me when you have a minute", "it was great seeing everyone last night", "the package should arrive tomorrow afternoon",
            "are we still meeting at the restaurant", "I forgot my charger at your house", "my phone is about to die",
            "could you please send me those pictures", "that sounds good to me", "I really appreciate your business",
            "the weather is supposed to be beautiful", "how much would it cost to paint the kitchen",
            "we need to order more supplies before friday", "she said the doctor appointment went well",
            "I think the problem is with the computer", "remember to bring your jacket because it will be cold",
            "maybe we could watch a movie together", "I have been waiting for almost an hour",
            "congratulations on your new job", "where did you park the truck", "the kids are finally asleep",
            "give me about fifteen minutes", "I am running a little late", "please let your brother know",
            "we had such a wonderful time", "how is your mother feeling", "there is something wrong with the engine",
            "I would rather stay here tonight")
        val SENTENCES = listOf("", "you are a", "I want to", "what the", "kill", "go")
    }
}
