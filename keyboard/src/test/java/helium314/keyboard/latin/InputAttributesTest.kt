// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ScriptUtils
import helium314.keyboard.latin.utils.WordBoxes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class InputAttributesTest {

    private fun createAttributes(inputType: Int, packageName: String = "com.example.app"): InputAttributes {
        val editorInfo = EditorInfo().apply {
            this.inputType = inputType
            this.packageName = packageName
        }
        return InputAttributes(editorInfo, false, null)
    }

    @Test
    fun testStandardSingleLineTextInputShouldAutoCorrect() {
        val attrs = createAttributes(InputType.TYPE_CLASS_TEXT)
        assertTrue("Standard single-line text input should autocorrect", attrs.mInputTypeShouldAutoCorrect)
    }

    @Test
    fun testMultiLineTextInputShouldAutoCorrect() {
        val attrs = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        assertTrue("Multi-line text input should autocorrect", attrs.mInputTypeShouldAutoCorrect)
    }

    @Test
    fun testShortMessageTextInputShouldAutoCorrect() {
        val attrs = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE)
        assertTrue("Short message text input should autocorrect", attrs.mInputTypeShouldAutoCorrect)
    }

    @Test
    fun testPasswordFieldsShouldNotAutoCorrect() {
        val attrsPassword = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertFalse(attrsPassword.mInputTypeShouldAutoCorrect)

        val attrsVisiblePassword = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        assertFalse(attrsVisiblePassword.mInputTypeShouldAutoCorrect)

        val attrsWebPassword = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        assertFalse(attrsWebPassword.mInputTypeShouldAutoCorrect)
    }

    @Test
    fun testEmailAndUriFieldsShouldNotAutoCorrect() {
        val attrsEmail = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        assertFalse(attrsEmail.mInputTypeShouldAutoCorrect)

        val attrsWebEmail = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        assertFalse(attrsWebEmail.mInputTypeShouldAutoCorrect)

        val attrsUri = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        assertFalse(attrsUri.mInputTypeShouldAutoCorrect)
    }

    @Test
    fun testWebEditTextShouldNotAutoCorrectUnlessExplicit() {
        val attrsWeb = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)
        assertFalse(attrsWeb.mInputTypeShouldAutoCorrect)
    }

    @Test
    fun testNoSuggestionsFlagShouldNotAutoCorrect() {
        val attrs = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        assertFalse(attrs.mInputTypeShouldAutoCorrect)
    }

    private fun offersWords(inputType: Int, packageName: String = "com.facebook.katana"): Boolean {
        val attributes = createAttributes(inputType, packageName)
        val settings = Settings.getInstance()
        settings.loadSettings(ApplicationProvider.getApplicationContext(), Locale.US, attributes, ScriptUtils.SCRIPT_LATIN)
        assertEquals(settings.current.needsToLookupSuggestions(), settings.current.isSuggestionsEnabledPerUserSettings())
        return settings.current.needsToLookupSuggestions()
    }

    @Test
    fun wordsAreOfferedAlsoWhereTheAppAsksForNone() {
        val none = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertTrue(offersWords(none))
        assertTrue(offersWords(none or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertTrue(offersWords(none or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE))
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)) // web pages can mix up the text when they ask for none
            assertFalse("0x%x".format(variation), offersWords(none or variation))
    }

    @Test
    fun nothingIsLearnedWhereUserNamesMayBeTyped() {
        val none = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertTrue(createAttributes(none).mMayHoldNonWords)
        assertFalse(createAttributes(none or InputType.TYPE_TEXT_FLAG_MULTI_LINE).mMayHoldNonWords)
        assertFalse(createAttributes(none or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).mMayHoldNonWords)
        assertFalse(createAttributes(InputType.TYPE_CLASS_TEXT).mMayHoldNonWords)
    }

    @Test
    fun theReportSaysWhyWithoutTheWords() {
        WordBoxes.clear()
        val none = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        fun open(type: Int) {
            offersWords(type)
            WordBoxes.opened(EditorInfo().apply { inputType = type; packageName = "com.facebook.katana" }, Settings.getValues(), true)
        }
        open(none)
        WordBoxes.offered(true)
        open(none or InputType.TYPE_TEXT_VARIATION_URI)
        open(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        WordBoxes.offered(true) // not counted for a password
        val lines = WordBoxes.summary(true)
        assertEquals(2, lines.size)
        assertTrue(lines[0], "asks for none" in lines[0] && "no words" in lines[0])
        assertTrue(lines[1], "words on" in lines[1] && "offered 1 times" in lines[1] && "facebook" in lines[1])
        assertFalse(WordBoxes.summary(false).any { "facebook" in it })
    }

    @Test
    fun testExplicitAutoCorrectFlagShouldAutoCorrect() {
        val attrs = createAttributes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertTrue(attrs.mInputTypeShouldAutoCorrect)
    }

    @Test
    fun testNoLearningPrivateImeOption() {
        fun noLearning(privateImeOptions: String?): Boolean {
            val editorInfo = EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT
                packageName = "com.example.ime"
                this.privateImeOptions = privateImeOptions
            }
            return InputAttributes(editorInfo, false, "com.example.ime").mNoLearning
        }
        assertFalse(noLearning(null))
        assertFalse(noLearning("com.other.noLearning")) // another package's option does not count
        assertTrue(noLearning("com.example.ime.noLearning"))
    }

    @Test
    fun testRestartedWebFieldIsTheSameInputType() {
        fun info(type: Int) = EditorInfo().apply { inputType = type; packageName = "org.mozilla.firefox" }
        val text = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE
        for (type in listOf(text, text or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)) {
            val attrs = createAttributes(type, "org.mozilla.firefox")
            assertTrue(attrs.mInputType != type) // the browser quirk applies
            assertTrue(attrs.isSameInputType(info(type)))
            assertFalse(attrs.isSameInputType(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)))
        }
    }
}
