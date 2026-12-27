package com.kafkasl.phonewhisper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/** An update must never cost someone a setting, a key, a word or a permission they gave. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateKeepsDataTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun names() = listOf(AppPrefs, DictationPrefs, Learner, Look, SetupActivity, Memory).flatMap { owner ->
        val type = if (owner is SetupActivity.Companion) SetupActivity::class.java else owner.javaClass
        type.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java && (it.name.startsWith("KEY") || it.name == "PREFS_NAME") }
            .map { it.isAccessible = true; "${type.simpleName}.${it.name}=${it.get(null)}" }
    }.toSet()

    /** The same rule as in the keyboard: add new names to the list, and never rename one without carrying its value over. */
    @Test fun `settings keep the names they are saved under`() {
        val known = javaClass.getResource("/saved-names-app.txt")!!.readText().lines().filter { it.isNotBlank() }.toSet()
        assertEquals("renamed or removed", emptySet<String>(), known - names())
        assertEquals("add these to saved-names-app.txt", emptySet<String>(), names() - known)
    }

    /** Android ties the data to the app id, and the bubble's switch, tile and updates to these names. */
    @Test fun `the app and its parts keep their names`() {
        assertEquals("app.holdtotalk", BuildConfig.APPLICATION_ID)
        assertEquals("com.kafkasl.phonewhisper.WhisperAccessibilityService", WhisperAccessibilityService::class.java.name)
        assertEquals("com.kafkasl.phonewhisper.TalkTile", TalkTile::class.java.name)
    }

    @Test fun `opening the app after an update changes no setting`() {
        val prefs = ctx.getSharedPreferences("phone_whisper_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("gemini_api_key", "k").putString("words_to_recognize", "Zentrova = zen trova")
            .putString("style_note", "short").putStringSet("blocked_apps", setOf("com.bank"))
            .putString("learned_words", """[{"word":"Bright Oak","heard":{"bright oh":3}}]""")
            .putString("start_sound", "OFF").putString("bubble_trigger", "TAP").putString("look_mode", Look.Mode.DARK.name)
            .putString("max_seconds", "300").putBoolean("live_typing", false).putBoolean("overlay_edge_left", true)
            .putBoolean("setup_done", true).putBoolean("asked_notifications", true).putInt("last_version_seen", 17).commit()
        val before = prefs.all - "last_version_seen"
        Updater.freshUrl = null
        Updater.updateUrl = "https://unused.invalid/latest.json"
        PhoneBackup.isFree = { false }
        org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().pause().stop().destroy()
        val after = prefs.all
        before.forEach { (key, value) -> assertEquals(key, value, after[key]) }
        assertEquals(listOf("Zentrova", "Bright Oak"), DictationPrefs.words(prefs).map { it.canonical })
    }
}
