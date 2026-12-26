// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.typed

import android.text.InputType.*
import android.view.inputmethod.EditorInfo
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class LastTypedBoxTest {
    private fun kept(type: Int, options: Int = 0) =
        LastTyped.isOrdinaryBox(EditorInfo().apply { inputType = type; imeOptions = options })

    @Test fun `messages are kept`() {
        assertTrue(kept(TYPE_CLASS_TEXT or TYPE_TEXT_FLAG_MULTI_LINE or TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertTrue(kept(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_SHORT_MESSAGE))
    }

    @Test fun `passwords, private boxes, numbers and addresses are never kept`() {
        for (variation in listOf(
            TYPE_TEXT_VARIATION_PASSWORD, TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, TYPE_TEXT_VARIATION_WEB_PASSWORD,
            TYPE_TEXT_VARIATION_EMAIL_ADDRESS, TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, TYPE_TEXT_VARIATION_URI
        )) assertFalse(kept(TYPE_CLASS_TEXT or variation), "$variation")
        assertFalse(kept(TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertFalse(kept(TYPE_CLASS_NUMBER))
        assertFalse(kept(TYPE_CLASS_PHONE))
        assertFalse(kept(TYPE_NULL))
    }
}
