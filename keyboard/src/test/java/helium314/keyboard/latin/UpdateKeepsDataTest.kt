// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import helium314.keyboard.latin.details.Detail
import helium314.keyboard.latin.details.MyDetails
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.KeptFile
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.lang.reflect.Modifier

/** An update must never cost someone a setting or anything the keyboard learned. */
@RunWith(RobolectricTestRunner::class)
class UpdateKeepsDataTest {
    private val context = RuntimeEnvironment.getApplication()
    private val prefs = context.prefs()

    /** Everything someone could have set, each with a value that isn't the default. */
    private fun customize() = prefs.edit {
        clear()
        names().forEach { (name, saved) ->
            // these hold formats of their own, and get real values below
            if (listOf("SUBTYPE", "TOOLBAR", "LAYOUT", "COLOR", "THEME", "VERSION", "PREFIX", "ORDER").any { it in name }) return@forEach
            when (val default = defaults[name]) {
                is Boolean -> putBoolean(saved, !default)
                is Int -> putInt(saved, default + 1)
                is Float -> putFloat(saved, default + 0.5f)
                is String -> putString(saved, default + "x")
            }
        }
        putBoolean(Settings.PREF_INCOGNITO_RESET, true)
        putBoolean(Settings.PREF_CRISP_CLICK_GIVEN, true)
        putString(Settings.PREF_KEYPRESS_SOUND_STYLE, "wood")
        putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true)
        putFloat(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX + "_false", 1.25f)
        putFloat(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX + "_true", 0.9f)
        putString(Settings.PREF_THEME_COLORS, "ocean")
        putString("user_colors_mine", "[]")
        putInt(Settings.PREF_VERSION_CODE, 1_000_017)
    }

    private val defaults: Map<String, Any?> = Defaults::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.name.startsWith("PREF_") }.associate { it.isAccessible = true; it.name to it.get(null) }

    // other tests share these settings
    @After
    fun tearDown() = prefs.edit(commit = true) { clear() }

    private fun names(): Map<String, String> = Settings::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java && it.name.startsWith("PREF_") }
        .associate { it.isAccessible = true; it.name to it.get(null) as String }

    @Test
    fun anUpdateChangesNoSetting() {
        customize()
        val before = prefs.all - Settings.PREF_VERSION_CODE
        assertTrue("only ${before.size} settings", before.size > 80)
        AppUpgrade.checkVersionUpgrade(context)
        LayoutUtilsCustom.removeMissingLayouts(context)
        assertEquals(before, prefs.all - Settings.PREF_VERSION_CODE)
        assertEquals(BuildConfig.VERSION_CODE, prefs.getInt(Settings.PREF_VERSION_CODE, 0))
    }

    /**
     * A setting that is saved under a new name is lost for everyone who had it. New settings are added to
     * saved-names.txt. A line is only changed or removed together with code that carries the old value over.
     */
    @Test
    fun settingsKeepTheNamesTheyAreSavedUnder() {
        val now = names().map { "${it.key}=${it.value}" }.toSet()
        val known = javaClass.getResource("/saved-names.txt")!!.readText().lines().filter { it.isNotBlank() }.toSet()
        assertEquals("renamed or removed", emptySet<String>(), known - now)
        assertEquals("add these to saved-names.txt", emptySet<String>(), now - known)
    }

    /** Android remembers the chosen keyboard by this name. With another one, the keyboard would switch itself off. */
    @Test
    fun theKeyboardKeepsItsName() {
        assertEquals("helium314.keyboard.latin.LatinIME", LatinIME::class.java.name)
    }

    @Test
    fun rememberedDetailsAreReadAsEarlierVersionsWroteThem() {
        val file = File(context.noBackupFilesDir, "my_details.json")
        file.writeText("""[{"text":"me@example.com","kind":"EMAIL","uses":7,"last":5},{"text":"x","kind":"FROM_LATER","uses":1,"last":1}]""")
        assertEquals(listOf(Detail("me@example.com", Detail.Kind.EMAIL, 7, 5)), MyDetails.read(context))
        assertTrue(file.exists())
    }

    @Test
    fun aFileThatCannotBeReadIsSetAside() {
        val file = File(context.noBackupFilesDir, "my_details.json")
        file.writeText("[{\"text\":\"me@exam")
        assertEquals(emptyList<Detail>(), MyDetails.read(context))
        assertFalse(file.exists())
        assertEquals("[{\"text\":\"me@exam", File(file.path + ".unreadable").readText())
        // and "delete everything" means that copy too
        MyDetails.deleteAll(context, null)
        assertFalse(File(file.path + ".unreadable").exists())
    }

    @Test
    fun anInterruptedSaveLeavesTheOldFile() {
        val file = File(context.filesDir, "kept.txt")
        KeptFile.write(file, "old")
        File(file.path + ".new").writeText("ha")
        assertEquals("old", KeptFile.read(file) { it })
        KeptFile.write(file, "new")
        assertEquals("new", KeptFile.read(file) { it })
        KeptFile.delete(file)
        assertNull(KeptFile.read(file) { it })
    }
}
