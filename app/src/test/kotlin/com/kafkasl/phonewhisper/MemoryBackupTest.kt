package com.kafkasl.phonewhisper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.details.Detail
import helium314.keyboard.latin.details.MyDetails
import helium314.keyboard.latin.memory.MemoryBackup
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What a lost phone gets back, and what must never leave it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryBackupTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val app = Memory.prefs(ctx)
    private val keyboard = DeviceProtectedUtils.getSharedPreferences(ctx)
    private val sent = linkedMapOf<String, ByteArray>()

    private fun file(name: String, text: String, dir: File = ctx.filesDir) = File(dir, name).apply { parentFile!!.mkdirs(); writeText(text) }
    private val roots = listOf(ctx.filesDir, DeviceProtectedUtils.getFilesDir(ctx))

    private fun send() {
        sent.clear()
        MemoryBackup.send(ctx, mapOf(Memory.NAME to app), Memory::staysHere) { assertTrue("${it.name} sent twice", sent.put(it.path, it.readBytes()) == null) }
    }

    /** As Android does it: an empty app gets the files back and is then told. */
    private fun newPhone(): Boolean {
        app.edit().clear().commit()
        keyboard.edit().clear().commit()
        (roots + ctx.noBackupFilesDir).forEach { it.deleteRecursively(); it.mkdirs() }
        for ((path, bytes) in sent) File(path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        return MemoryBackup.bringBack(ctx, mapOf(Memory.NAME to app))
    }

    @Test fun `everything learned comes back on a new phone`() {
        Learner.learn(app, Learner.Fix("acne", "Acme"))
        app.edit().putString(DictationPrefs.KEY_STYLE, "Short and friendly").putString(DictationPrefs.KEY_WORDS, "Maria Gonzalez")
            .putStringSet(DictationPrefs.KEY_BLOCKED_APPS, setOf("com.bank", "com.other")).commit()
        keyboard.edit().putBoolean("b", false).putInt("i", 7).putLong("l", 1L shl 40).putFloat("keyboard_height_scale", 1.15f).commit()
        val details = """[{"text":"jane@example.com","kind":"${Detail.Kind.EMAIL.name}","uses":3,"last":5}]"""
        file("my_details.json", details, ctx.noBackupFilesDir)
        file("UserHistoryDictionary.en_US/UserHistoryDictionary.en_US.body", "history")
        file("blacklists/en.txt", "blocked", roots[1])
        file("words_to_bring_back.txt", "Gonzalez") // from an earlier restore, not yet in the personal dictionary
        send()
        assertTrue(newPhone())
        assertEquals(listOf("Acme"), Learner.all(app).map { it.word })
        assertEquals("Short and friendly", DictationPrefs.style(app))
        assertEquals("Maria Gonzalez", app.getString(DictationPrefs.KEY_WORDS, ""))
        assertEquals(setOf("com.bank", "com.other"), DictationPrefs.blockedApps(app))
        val set = mapOf("b" to false, "i" to 7, "l" to (1L shl 40), "keyboard_height_scale" to 1.15f)
        assertEquals(set, keyboard.all.filterKeys { it in set }) // next to what the keyboard wrote by itself
        assertEquals(listOf("jane@example.com"), MyDetails.read(ctx).map { it.text })
        assertEquals("history", File(ctx.filesDir, "UserHistoryDictionary.en_US/UserHistoryDictionary.en_US.body").readText())
        assertEquals("Gonzalez", File(ctx.filesDir, "words_to_bring_back.txt").readText())
        assertEquals("blocked", File(roots[1], "blacklists/en.txt").readText())
        assertTrue("nothing prepared stays behind", ctx.filesDir.list()!!.none { it == "memory_backup" })
    }

    @Test fun `keys, recordings, clipboard and typed texts never leave`() {
        val keys = listOf(AppPrefs.KEY_GEMINI_API_KEY, AppPrefs.KEY_ELEVENLABS_API_KEY, AppPrefs.KEY_CLEANUP_API_KEY)
        app.edit().apply { keys.forEach { putString(it, "SECRET") } }.commit()
        app.edit().putString(AppPrefs.KEY_CLEANUP_BASE_URL, "https://me:SECRET@example.com/v1").putString("other_url", "https://example.com/v1?key=SECRET").commit()
        keyboard.edit().putString("pinned_clips", "SECRET").putString("groq_token", "SECRET").commit()
        file("recordings/a.wav", "SECRET")
        file("clipboard_images/img_1.jpg", "SECRET")
        file("last_typed.json", "SECRET", ctx.noBackupFilesDir)
        file("models/x/dicts/a/b.dict", "SECRET")
        file("diag.txt", "SECRET")
        file("dicts/en-US/main.dict", "SECRET") // no secret, but the app brings it along
        ctx.getDatabasePath("x").parentFile!!.mkdirs()
        send()
        assertTrue(sent.isNotEmpty())
        for ((path, bytes) in sent) assertFalse(path, "SECRET" in String(bytes))
    }

    @Test fun `a key in a backup file is not taken over`() {
        val folder = File(ctx.filesDir, "memory_backup")
        file("${folder.name}/${Memory.NAME}.json", """{"gemini_api_key":{"type":"string","value":"x"},"style_note":{"type":"string","value":"y"}}""")
        MemoryBackup.bringBack(ctx, mapOf(Memory.NAME to app))
        assertEquals(setOf("style_note"), app.all.keys)
    }

    @Test fun `a new phone goes through its own setup`() {
        app.edit().putBoolean(SetupActivity.KEY_DONE, true).putInt(AppPrefs.KEY_OVERLAY_Y, 900).putString(AppPrefs.KEY_LOCAL_MODEL, "m").commit()
        send()
        newPhone()
        assertEquals(emptySet<String>(), app.all.keys)
    }

    @Test fun `too many pictures don't push out what was learned`() {
        file("UserHistoryDictionary.en/UserHistoryDictionary.en.body", "history")
        java.io.RandomAccessFile(file("custom_background_image", ""), "rw").use { it.setLength(MemoryBackup.MOST_BYTES) }
        send()
        assertTrue(sent.keys.any { it.endsWith("en.body") })
        assertTrue(sent.values.sumOf { it.size.toLong() } <= MemoryBackup.MOST_BYTES)
        assertTrue(sent.keys.none { it.endsWith("custom_background_image") })
    }

    @Test fun `an ordinary service address goes along`() {
        app.edit().putString(AppPrefs.KEY_CLEANUP_BASE_URL, AppPrefs.DEFAULT_CLEANUP_BASE_URL).commit()
        send()
        newPhone()
        assertEquals(AppPrefs.DEFAULT_CLEANUP_BASE_URL, app.getString(AppPrefs.KEY_CLEANUP_BASE_URL, null))
    }

    @Test fun `a backup waits for a dictation, but not for ever`() {
        var asked = 0
        var stops = 0
        fun now() = android.os.SystemClock.elapsedRealtime()
        Memory.letWordsLand(now(), { ++asked < 5 }, { stops++ }, step = 1)
        assertEquals(6, asked) // looks once more, as words land just after
        assertEquals(0, stops)
        java.util.concurrent.CompletableFuture.runAsync { Memory.letWordsLand(now(), { true }, { stops++ }, stopAfter = 0, longest = 0, step = 1) }
            .get(5, java.util.concurrent.TimeUnit.SECONDS)
        // shared, so other tests may have left them in the middle of something
        Repair.working.clear()
        WhisperAccessibilityService.instance = null
        val state = Updater::class.java.getDeclaredField("state").apply { isAccessible = true }
        state.set(Updater, Updater.State(Updater.Stage.INSTALLING))
        assertTrue(Memory.isBusy())
        state.set(Updater, Updater.State(Updater.Stage.IDLE))
        assertFalse(Memory.isBusy())
    }

    @Test fun `a long dictation is ended in time for its words to land`() {
        var talking = true
        var stops = 0
        Memory.letWordsLand(android.os.SystemClock.elapsedRealtime(), { talking }, { stops++; talking = false }, stopAfter = 0, longest = 60_000, step = 1)
        assertEquals(1, stops)
        assertFalse(talking)
    }

    @Test fun `a dictation that starts while the backup is written is waited for`() {
        val talking = java.util.concurrent.atomic.AtomicInteger(0)
        var written = false
        Memory.betweenDictations({ talking.getAndUpdate { maxOf(0, it - 1) } > 0 }, step = 1) {
            written = true
            talking.set(5)
        }
        assertTrue(written)
        assertEquals(0, talking.get())
    }

    @Test fun `only an encrypted copy goes to the cloud`() {
        assertEquals(Memory.Plan.NOTHING, Memory.plan(toPhone = false, encrypted = false, on = true))
        assertEquals(Memory.Plan.ALL, Memory.plan(toPhone = false, encrypted = true, on = true))
        assertEquals(Memory.Plan.EMPTY, Memory.plan(toPhone = false, encrypted = true, on = false))
        assertEquals(Memory.Plan.ALL, Memory.plan(toPhone = true, encrypted = false, on = false))
    }
}
