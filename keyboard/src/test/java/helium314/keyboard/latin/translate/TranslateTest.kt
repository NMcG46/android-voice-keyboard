// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.translate

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.keyboard.MenuTile
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class TranslateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `what is selected comes first, then the box, then the clipboard`() {
        assertEquals("a", Translate.source("a", "b", "c")!!.text)
        assertTrue(Translate.source("a", "b", "c")!!.selection)
        assertFalse(Translate.source(" ", "b", "c")!!.copied)
        assertEquals("c", Translate.source(null, "", "c")!!.text)
        assertTrue(Translate.source(null, null, "c")!!.copied)
        assertNull(Translate.source(null, " ", null))
    }

    @Test fun `every language has a name and shows up once`() {
        val languages = Translate.languages(context, "pl")
        assertEquals("pl", languages.first())
        assertEquals(languages.distinct(), languages)
        assertTrue(languages.size > 30)
        for (code in languages) assertFalse(Translate.nameOf(code, Locale.ENGLISH).equals(code, true), code)
    }

    @Test fun `a menu that was rearranged gets the new tile once`() {
        val prefs = context.prefs()
        MenuTile.save(prefs, listOf(MenuTile.SETTINGS, MenuTile.SIZE))
        repeat(2) { MenuTile.addNew(prefs, MenuTile.TRANSLATE) }
        assertEquals(listOf(MenuTile.SETTINGS, MenuTile.SIZE, MenuTile.TRANSLATE), MenuTile.shown(prefs))
        prefs.edit().remove(Settings.PREF_MENU_TILES).commit()
        MenuTile.addNew(prefs, MenuTile.TRANSLATE)
        assertFalse(prefs.contains(Settings.PREF_MENU_TILES))
    }
}
