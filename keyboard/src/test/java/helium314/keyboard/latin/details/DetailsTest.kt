// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.details

import android.text.InputType.*
import android.view.inputmethod.EditorInfo
import helium314.keyboard.latin.details.Detail.Kind.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class DetailsTest {
    private val chat = BoxKind(emptySet(), true)
    private val emailBox = BoxKind(setOf(EMAIL), false)
    private val phoneBox = BoxKind(setOf(PHONE), false)
    private val jane = Detail("jane.doe@outlook.com", EMAIL, 3, 5)
    private val shop = Detail("shop@example.org", EMAIL, 1, 9)
    private val phone = Detail("(415) 555-0132", PHONE, 2, 3)
    private val home = Detail("123 Maple Street, Springfield, IL 62704", ADDRESS, 2, 2)
    private val all = listOf(jane, phone, home, shop)

    private fun kind(type: Int, hint: String = "", options: Int = 0) =
        BoxKind.of(EditorInfo().apply { inputType = type; hintText = hint; imeOptions = options })
    private fun found(text: String, box: BoxKind = chat) = Details.find(text, box).map { it.first }
    private fun offered(before: String, box: BoxKind = chat, known: List<Detail> = all) = Details.offers(before, box, known).map { it.ending ?: it.text }

    @Test fun `details are found in what is typed`() {
        assertEquals(listOf("jane.doe@outlook.com"), found("sure, write to jane.doe@outlook.com."))
        assertEquals(listOf("(415) 555-0132"), found("call me at (415) 555-0132 tomorrow"))
        assertEquals(listOf("+44 20 7946 0958"), found("it's +44 20 7946 0958"))
        assertEquals(listOf("123 Maple Street, Springfield, IL 62704"), found("I'm at 123 Maple Street, Springfield, IL 62704 now"))
        assertEquals(listOf("9 N Oak Hill Dr Apt 4"), found("come to 9 N Oak Hill Dr Apt 4"))
        assertEquals(listOf("4155550132"), found("4155550132", phoneBox))
        assertEquals(listOf("janedoe88"), found("janedoe88", BoxKind(setOf(USERNAME), false)))
    }

    @Test fun `cards, codes and ordinary text are not`() {
        for (text in listOf("4111 1111 1111 1111", "4111111111111111", "my code is 482913", "4155550132", "123-45-6789", "see you at 5 or 6",
            "@jane look", "jane@home", "2 or 3 people on the way here", "https://jane:x@example.com/a", "378282246310005", "10 minutes down the road", "order 112-3456789-0123456"))
            assertEquals(emptyList(), found(text), text)
        for (text in listOf("4111111111111111", "482913", "378282246310005", "123456789")) assertEquals(emptyList(), found(text, phoneBox), text)
        assertEquals(emptyList(), found("hunter2x", emailBox))
    }

    @Test fun `boxes for secrets are left alone`() {
        val nothing = BoxKind(emptySet(), false)
        for (variation in listOf(TYPE_TEXT_VARIATION_PASSWORD, TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, TYPE_TEXT_VARIATION_WEB_PASSWORD, TYPE_TEXT_VARIATION_URI))
            assertEquals(nothing, kind(TYPE_CLASS_TEXT or variation), "$variation")
        for (hint in listOf("Password", "Enter code", "Card number", "One-time PIN", "OTP", "Social Security number", "Username or password"))
            assertEquals(nothing, kind(TYPE_CLASS_TEXT, hint), hint)
        val private = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertEquals(nothing, kind(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_PASSWORD, options = private))
        assertEquals(nothing, kind(TYPE_CLASS_TEXT, "Security code", private))
        assertEquals(nothing, kind(TYPE_CLASS_NUMBER))
        assertEquals(nothing, kind(TYPE_NULL))
    }

    @Test fun `boxes say what they want`() {
        assertEquals(chat, kind(TYPE_CLASS_TEXT, "Message"))
        assertEquals(emailBox, kind(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
        assertEquals(emailBox, kind(TYPE_CLASS_TEXT, "Email address"))
        assertEquals(BoxKind(setOf(EMAIL, PHONE), false), kind(TYPE_CLASS_TEXT, "Mobile number or email"))
        assertEquals(phoneBox, kind(TYPE_CLASS_PHONE))
        assertEquals(phoneBox, kind(TYPE_CLASS_NUMBER, "Phone"))
        assertEquals(BoxKind(setOf(ADDRESS), false), kind(TYPE_CLASS_TEXT, "Street address"))
    }

    @Test fun `sign-in boxes that ask keyboards not to learn still get the account`() {
        val private = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val box = kind(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_EMAIL_ADDRESS, options = private)
        assertEquals(emailBox, box)
        assertEquals("jane.doe@outlook.com", offered("", box).first())
    }

    @Test fun `an account name is one word that was typed`() {
        fun name(opened: String, text: String, typed: String = text, box: BoxKind = chat) =
            DetailsInBox().run { open(opened, box); see(text, typed, false); accountName(typed) }
        assertEquals("janedoe88", name("", "janedoe88"))
        assertEquals("janedoe88", name("", "janedoe", "janedoe88"))
        assertEquals(null, name("janedoe88", "janedoe88"), "it was there before")
        for (text in listOf("two words", "482913", "")) assertEquals(null, name("", text), text)
        assertEquals(null, name("", "janedoe88", box = emailBox))
    }

    @Test fun `offered whole, right away where asked for, after two letters elsewhere`() {
        assertEquals(listOf("jane.doe@outlook.com", "shop@example.org"), offered("", emailBox))
        assertEquals(listOf("shop@example.org"), offered("s", emailBox))
        assertEquals(emptyList(), offered("write to j"))
        assertEquals(listOf("jane.doe@outlook.com"), offered("write to ja"))
        assertEquals(emptyList(), offered("my sh"), "used once, so it waits for one more letter")
        assertEquals(listOf("shop@example.org"), offered("my sho"))
        assertEquals(listOf("(415) 555-0132"), offered("415", phoneBox))
        assertEquals(listOf("(415) 555-0132"), offered("415-55", phoneBox))
        assertEquals(listOf(home.text), offered("I live at 123 Map"))
        assertEquals(emptyList(), offered(""))
        assertEquals(emptyList(), offered("jane.doe@outlook.com", emailBox))
        assertEquals(9, Details.offers("x jane.doe@", chat, all).first().replaces)
    }

    @Test fun `endings after the at sign, the usual one first`() {
        assertEquals("@gmail.com", offered("bob@", emailBox, emptyList()).first())
        assertEquals("@outlook.com", offered("bob@", emailBox).first())
        assertEquals(listOf("@outlook.com"), offered("mail bob@o"))
        assertEquals("bob@outlook.com", Details.offers("mail bob@o", chat, all).first().text)
        assertEquals(5, Details.offers("mail bob@o", chat, all).first().replaces)
        // the whole address is known, so its ending isn't offered again
        assertEquals("jane.doe@outlook.com", offered("jane.doe@", emailBox).first())
        assertFalse("@outlook.com" in offered("jane.doe@", emailBox))
        // mentions, finished addresses, and places without email
        for (text in listOf("@", "hey @", "hey @ja", "bob@gmail.com", "see x.com/a@")) assertEquals(emptyList(), offered(text, known = emptyList()), text)
        assertEquals(emptyList(), offered("bob@", phoneBox))
    }

    @Test fun `counted once per text, only when it is finished`() {
        val box = DetailsInBox()
        box.open("", chat)
        for (text in listOf("me: a@b.co", "me: a@b.com", "me: a@b.com ok")) assertEquals(emptyList(), box.see(text, text, false))
        assertEquals(listOf("a@b.com" to EMAIL), box.see("", "me: a@b.com ok", false))
        assertEquals(emptyList(), box.leave(""), "already counted")
        // sent before the last letters were read
        box.open("", chat)
        box.see("a@b.co", "a@b.co", false)
        assertEquals(listOf("a@b.com" to EMAIL), box.see("", "a@b.com", false))
        // deleted, or it was there before
        box.open("", chat)
        box.see("a@b.com", "a@b.com", false)
        assertEquals(emptyList(), box.see("", "a@b.com", true))
        box.open("reply to a@b.com", chat)
        box.see("reply to a@b.com yes", "reply to a@b.com yes", false)
        assertEquals(emptyList(), box.leave("reply to a@b.com yes"))
    }

    @Test fun `the same one is not kept twice, and the least used go first`() {
        val twice = Details.used(Details.used(emptyList(), listOf("(415) 555-0132" to PHONE), 1), listOf("415-555-0132" to PHONE), 2)
        assertEquals(listOf(Detail("415-555-0132", PHONE, 2, 2)), twice)
        var known = twice
        for (i in 0..Details.MOST + 5) known = Details.used(known, listOf("a$i@b.com" to EMAIL), 10L + i)
        assertEquals(Details.MOST, known.size)
        assertTrue(known.first().kind == PHONE && known.any { it.text == "a${Details.MOST + 5}@b.com" })
    }
}
