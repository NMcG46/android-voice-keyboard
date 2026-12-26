// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.look.ReadyLook
import helium314.keyboard.latin.look.SavedLook
import helium314.keyboard.latin.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SavedLookTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("looks", 0)

    @Test
    fun readyLooksComeBackAsSaved() {
        ReadyLook.entries.forEach { look ->
            SavedLook("", look.values).use(prefs)
            assertEquals(look.values, SavedLook.now(prefs, "").values)
            SavedLook.save(prefs, listOf(SavedLook.now(prefs, "My look 1")))
            assertEquals("My look 1", SavedLook.mine(prefs).single().name)
            assertEquals(look.values, SavedLook.mine(prefs).single().values)
        }
    }

    @Test
    fun aLookLeavesEverythingElseAlone() {
        prefs.edit { putBoolean(Settings.PREF_SOUND_ON, false); putFloat(Settings.PREF_KEY_DEPTH, 3f) }
        SavedLook("", ReadyLook.START.values).use(prefs)
        assertFalse(prefs.getBoolean(Settings.PREF_SOUND_ON, true))
        assertFalse(prefs.contains(Settings.PREF_KEY_DEPTH))
    }

    @Test
    fun readyLooksUseColorsThatExist() {
        val themes = KeyboardTheme.getAvailableDefaultColors(prefs, false)
        ReadyLook.entries.mapNotNull { it.values[Settings.PREF_THEME_COLORS] }.forEach { assertTrue("$it", it in themes) }
    }

    @Test
    fun brokenSavesAreIgnored() {
        prefs.edit { putString(Settings.PREF_MY_LOOKS, "[{\"name\":\"x\",\"values\":{\"key_depth\":\"Fabc\"}}]") }
        assertTrue(SavedLook.mine(prefs).single().values.isEmpty())
        prefs.edit { putString(Settings.PREF_MY_LOOKS, "nonsense") }
        assertTrue(SavedLook.mine(prefs).isEmpty())
    }
}
