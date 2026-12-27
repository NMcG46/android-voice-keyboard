package com.kafkasl.phonewhisper

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ScreensTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    init { PhoneBackup.isFree = { false }; org.robolectric.shadows.ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false) }
    init { Updater.updateUrl = "http://127.0.0.1:1/none"; Updater.freshUrl = null }
    private fun prefs() = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun android.app.Activity.tap(label: String) {
        var v: View = texts(window.decorView).first { it.text.toString() == label }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
    }

    private fun setup(step: SetupActivity.Step) = Robolectric.buildActivity(
        SetupActivity::class.java,
        Intent(ctx, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_STEP, step.name)
    ).setup().get()

    /** Saves a picture of the screen when SCREENSHOT_DIR is set. */
    private fun shoot(root: View, name: String) {
        val dir = System.getenv("SCREENSHOT_DIR") ?: return
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `every setup screen draws`() {
        for (step in SetupActivity.Step.entries) {
            val a = setup(step)
            assertTrue(texts(a.window.decorView).size > 2)
            shoot(a.window.decorView, "${step.ordinal}-${step.name}")
        }
    }

    @Test fun `opening the app the first time starts setup`() {
        val a = Robolectric.buildActivity(MainActivity::class.java).create().get()
        assertEquals(SetupActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        assertTrue(a.isFinishing)
    }

    @Test fun `setup buttons open the right places`() {
        fun opened(step: SetupActivity.Step, label: String): Intent {
            val a = setup(step)
            a.tap(label)
            return shadowOf(a).nextStartedActivity
        }
        assertEquals(SetupLinks.GEMINI_KEYS, opened(SetupActivity.Step.KEY, "Get my free key").dataString)
        shadowOf(ctx.packageManager).setCanRequestPackageInstalls(false)
        val updates = opened(SetupActivity.Step.UPDATES, "Allow updates")
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, updates.action)
        assertEquals("package:${ctx.packageName}", updates.dataString)
    }

    private fun setBlocked(blocked: Boolean) = shadowOf(ctx.getSystemService(AppOpsManager::class.java)).setMode(
        "android:access_restricted_settings", Process.myUid(), ctx.packageName,
        if (blocked) AppOpsManager.MODE_ERRORED else AppOpsManager.MODE_ALLOWED)

    @Test fun `bubble step walks through the restricted settings block`() {
        setBlocked(true)
        val controller = Robolectric.buildActivity(SetupActivity::class.java,
            Intent(ctx, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_STEP, SetupActivity.Step.BUBBLE.name)).setup()
        val a = controller.get()
        fun shows(text: String) = texts(a.window.decorView).any { it.text.contains(text) }
        fun comeBack() { controller.pause().resume(); shadowOf(Looper.getMainLooper()).idle() }

        assertTrue(shows("will block this the first time"))
        shoot(a.window.decorView, "2a-blocked-first")
        a.tap("Open accessibility settings")
        comeBack()
        assertTrue(shows("Allow restricted settings"))
        shoot(a.window.decorView, "2b-allow")
        a.tap("Open app info")
        val opened = shadowOf(a).peekNextStartedActivity()
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        setBlocked(false)
        shadowOf(a).clearNextStartedActivities()
        comeBack()
        // Nothing left to read first, so the switch opens by itself.
        assertNotNull(shadowOf(a).nextStartedActivity)
        comeBack()
        assertTrue(shows("Turn the switch on"))
        shoot(a.window.decorView, "2c-turn-on")
    }

    @Test fun `accessibility button falls back when a phone lacks the closer screens`() {
        shadowOf(ctx as android.app.Application).checkActivities(true)
        shadowOf(ctx.packageManager).addResolveInfoForIntent(
            SetupLinks.accessibility(ctx).last(), android.content.pm.ResolveInfo().apply {
                activityInfo = android.content.pm.ActivityInfo().apply { packageName = "com.android.settings"; name = "A" }
            })
        val a = setup(SetupActivity.Step.TRY)
        SetupLinks.open(a, *SetupLinks.accessibility(a))
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(a).nextStartedActivity.action)
    }

    @Test fun `stage works without an answer from Android`() {
        fun stage(switch: Boolean, allow: Boolean) = RestrictedSettings.stage(null, switch, allow)
        assertEquals(RestrictedSettings.Stage.TURN_ON, stage(false, false))
        assertEquals(RestrictedSettings.Stage.ALLOW, stage(true, false))
        assertEquals(RestrictedSettings.Stage.TURN_ON, stage(true, true))
    }

    private fun shootWhole(a: android.app.Activity, name: String) {
        val scroll = (a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0).let { if (it is SlideBack) it.page else it } as ViewGroup
        val page = scroll.getChildAt(0)
        page.measure(View.MeasureSpec.makeMeasureSpec(scroll.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        page.layout(0, 0, page.measuredWidth, maxOf(page.measuredHeight, scroll.height))
        val dir = System.getenv("SCREENSHOT_DIR") ?: return
        val bmp = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Look.BACKGROUND)
        page.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shootSheet(a: android.app.Activity, name: String) {
        val v = Sheet.latest!!.content
        v.measure(View.MeasureSpec.makeMeasureSpec(a.window.decorView.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        shoot(v, name)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))

    private fun ready() {
        prefs().edit().putBoolean(SetupActivity.KEY_DONE, true).putString(AppPrefs.KEY_GEMINI_API_KEY, "k".repeat(39)).commit()
        shadowOf(ctx as android.app.Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        shadowOf(ctx.packageManager).setCanRequestPackageInstalls(true)
    }

    @Test fun `finishing setup opens a working main screen`() {
        setup(SetupActivity.Step.TRY).tap("Finish")
        assertTrue(SetupActivity.isDone(ctx))
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.tap("Voice"); idle()
        a.tap("Focus on my voice")
        assertEquals(false, DictationPrefs.focusVoice(prefs()))
        a.onBackPressedDispatcher.onBackPressed(); idle()
        assertNotNull(texts(a.window.decorView).firstOrNull { it.text.toString() == "Your words" })
    }

    @Test fun `every page and sheet draws, light and dark`() {
        ready()
        prefs().edit().putString(DictationPrefs.KEY_WORDS, "Maria Gonzalez\nAcme Plumbing").commit()
        val realAsk = Health.ask
        Health.ask = { _, done -> done(null) }
        val server = okhttp3.mockwebserver.MockWebServer()
        repeat(9) { server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"versionCode":1,"apkUrl":"https://x.test/a","sha256":"0"}""")) }
        Updater.updateUrl = server.url("/latest.json").toString()
        WhisperAccessibilityService.instance = Robolectric.buildService(WhisperAccessibilityService::class.java).get()
        RecordingStore.upsertClip(ctx, SavedClip("a", "/none", System.currentTimeMillis() - 300_000, 9, "x", "EN", "en", "", "See you Thursday at six.", RecordingStore.STATUS_COMPLETED))
        try {
            for (mode in listOf(Look.Mode.LIGHT, Look.Mode.DARK)) {
                Look.setMode(ctx, mode)
                val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
                assertEquals(mode == Look.Mode.DARK, Look.dark)
                val end = System.nanoTime() + 5_000_000_000
                while (Updater.state.stage != Updater.Stage.CURRENT && System.nanoTime() < end) { idle(); Thread.sleep(20) }
                idle()
                assertTrue(Health.now(ctx).detail.startsWith("Up to date"))
                val n = "20-${mode.name.lowercase()}"
                shoot(a.window.decorView, "$n-home")
                fun page(tile: String, shown: String, vararg sheets: String) {
                    a.tap(tile); idle()
                    assertTrue("$shown not on $tile", texts(a.window.decorView).any { it.text.toString() == shown })
                    shootWhole(a, "$n-$tile")
                    for (s in sheets) { a.tap(s); idle(); shootSheet(a, "$n-$tile-$s"); Sheet.latest!!.close(); idle() }
                    a.onBackPressedDispatcher.onBackPressed(); idle()
                }
                page("Bubble", "Reset its place", "How it works")
                page("Voice", "Start sound", "Start sound", "Longest dictation")
                page("Your words", "Back up to Google", "Words to recognize", "Learn from old chats", "How the backup works")
                page("Messages", "Language", "Language", "Use the chat for context")
                page("Recent", "See you Thursday at six.")
                page("Theme", "Dark")
                page("Help", "Test everything", "Stays on", "Start sound", "Talk without holding")
                run { a.tap("Help"); idle(); assertTrue(texts(a.window.decorView).any { "Google accepts your key" in it.text }); a.onBackPressedDispatcher.onBackPressed(); idle() }
                page("Speech", "Service", "Service", "Google key")
                a.tap("About"); idle(); shootWhole(a, "$n-About")
                a.tap("Credits"); idle(); shootWhole(a, "$n-Credits")
                a.tap("Hold to Talk GPL 3"); idle(); assertTrue(texts(Sheet.latest!!.content).any { "GNU GENERAL PUBLIC LICENSE" in it.text }); Sheet.latest!!.close()
                a.onBackPressedDispatcher.onBackPressed(); idle()
                a.tap("Report a bug"); idle(); shootWhole(a, "$n-bug")
                a.onBackPressedDispatcher.onBackPressed(); idle(); a.onBackPressedDispatcher.onBackPressed(); idle()
                a.tap("Backup"); idle(); shootSheet(a, "$n-Backup")
            }
        } finally {
            server.shutdown()
            Health.ask = realAsk
            WhisperAccessibilityService.instance = null
            Look.setMode(ctx, Look.Mode.LIGHT); Look.follow(ctx)
        }
    }

    private fun views(v: View): List<View> = if (v is ViewGroup) listOf<View>(v) + (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else listOf(v)

    private fun main(): MainActivity {
        ready()
        return Robolectric.buildActivity(MainActivity::class.java).setup().get().also { idle() }
    }
    private fun MainActivity.page() = views(window.decorView).filterIsInstance<SlideBack>().single()
    private fun MainActivity.shows(text: String) = texts(page().page!!).any { it.text.startsWith(text) }

    @Test fun `every search result is where the search says`() {
        val a = main()
        val show = MainActivity::class.java.getDeclaredMethod("show", MainActivity.Page::class.java).apply { isAccessible = true }
        for ((page, entries) in AppSearch.APP.groupBy { it.page!! }) {
            show(a, page); idle()
            for (e in entries) assertTrue("${e.title} on $page", a.shows(e.title))
            if (page.closing.isNotEmpty()) assertTrue(a.shows(page.closing))
        }
    }

    @Test fun `search understands everyday words`() {
        fun first(asked: String) = AppSearch.find(asked, AppSearch.APP).firstOrNull()?.title
        assertEquals("Start sound", first("beep"))
        assertEquals("Start sound", first("change the start sound"))
        assertEquals("Dark", first("dark mode"))
        assertEquals("Words to recognize", first("names"))
        assertEquals("Language", first("spanish"))
        assertEquals("Storage", first("storge"))
        assertEquals("Google key", first("api key"))
        assertEquals("Back up to Google", first("lost phone"))
        assertNull(first("zebra"))
        assertNull(first("  "))
    }

    @Test fun `search finds the keyboard's settings too`() {
        AppSearch.gather(ctx)
        val hits = AppSearch.find("vibration", AppSearch.all)
        assertTrue(hits.map { it.title }.toString(), hits.any { it.page == null })
        assertEquals("helium314.keyboard.settings.SettingsActivity", hits.first { it.page == null }.open!!(ctx).component!!.className)
        assertEquals("Start sound", AppSearch.find("beep", AppSearch.all).first().title)
        val sizes = AppSearch.find("suggestions size", AppSearch.all).map { it.title }
        assertEquals(sizes.toString(), "Size of suggested words", sizes.first())
    }

    @Test fun `searching opens the page and back leads home`() {
        val a = main()
        val pill = views(a.window.decorView).filterIsInstance<SearchPill>().single()
        shoot(a.window.decorView, "30-search-rest")
        pill.performClick(); idle()
        assertTrue(a.shows("People often look for"))
        pill.box.setText("beep"); idle()
        shoot(a.window.decorView, "31-search")
        a.tap("Start sound"); idle()
        assertTrue(a.shows("Focus on my voice"))
        assertEquals("", pill.box.text.toString())
        a.onBackPressedDispatcher.onBackPressed(); idle()
        assertTrue(a.shows("Your words"))
        assertFalse(a.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test fun `a page follows the finger back`() {
        val a = main()
        a.tap("Voice"); idle()
        val slide = a.page()
        var time = 1000L
        fun touch(action: Int, x: Float) {
            time += 16
            val ev = android.view.MotionEvent.obtain(1000, time, action, x, 600f, 0)
            slide.dispatchTouchEvent(ev); ev.recycle()
        }
        fun drag(to: Float) {
            touch(android.view.MotionEvent.ACTION_DOWN, 100f)
            var x = 100f
            while (x < to) { x += 8f; touch(android.view.MotionEvent.ACTION_MOVE, x) }
            repeat(12) { touch(android.view.MotionEvent.ACTION_MOVE, x) }
        }
        val voice = slide.page!!
        drag(slide.width * 0.35f)
        assertTrue(voice.translationX > 0 && slide.childCount == 2)
        idle()
        shoot(a.window.decorView, "32-slide")
        touch(android.view.MotionEvent.ACTION_UP, slide.width * 0.35f); idle()
        // Let go early: it springs back, and nothing changed.
        assertTrue(a.shows("Focus on my voice") && slide.childCount == 1 && voice.translationX == 0f)
        drag(slide.width * 0.8f)
        touch(android.view.MotionEvent.ACTION_UP, slide.width * 0.8f); idle()
        assertTrue(a.shows("Your words") && slide.childCount == 1)
        // Home has nothing under it.
        drag(slide.width * 0.8f)
        assertEquals(1, slide.childCount)
        touch(android.view.MotionEvent.ACTION_UP, slide.width * 0.8f)
    }

    @Test fun `a copied key goes in by itself`() {
        assertTrue(GeminiKey.looksCopied("AIza" + "x".repeat(35)))
        assertFalse(GeminiKey.looksCopied("see you at the store on Thursday"))
        assertFalse(GeminiKey.looksCopied("https://example.com/AIzaxxxxxxxxxxxxxxxxxx"))
    }

    @Test fun `help speaks the phone's own words`() {
        val s23 = Phone("samsung", "SM-S916U", 36, "16", Phone.oneUiOf(170500))
        assertEquals("Galaxy S23+", s23.name)
        assertEquals("Android 16, One UI 8.5", s23.system)
        assertEquals("Installed apps", s23.accessibilityGroup)
        assertEquals("App was denied access", s23.blockedTitle)
        assertEquals("Samsung Galaxy", Phone("samsung", "SM-A999B", 34, "14").name)
        val pixel = Phone("Google", "Pixel 9", 34, "14")
        assertEquals("Pixel 9", pixel.name)
        assertEquals("Restricted setting", pixel.blockedTitle)
        assertEquals("Downloaded apps", pixel.accessibilityGroup)
        assertEquals("Motorola edge 50", Phone("motorola", "edge 50", 34, "14").name)
        assertEquals("6.1", Phone.oneUiOf(150100))
        assertNull(Phone.oneUiOf(0))
    }

    @Test fun `the keyboard step leads from the list to the picker to done`() {
        val real = Phone.current
        Phone.current = Phone("samsung", "SM-S916U", 36, "16", "8.5")
        try {
            val c = Robolectric.buildActivity(SetupActivity::class.java, Intent(ctx, SetupActivity::class.java)
                .putExtra(SetupActivity.EXTRA_STEP, "KEYBOARD").putExtra(SetupActivity.EXTRA_ONLY, true)).setup()
            val a = c.get()
            fun shows(text: String) = texts(a.window.decorView).any { text in it.text }
            assertTrue(shows("Keyboard list and default"))
            shoot(a.window.decorView, "21-keyboard-off")
            a.tap("Open the keyboard list")
            assertEquals(Settings.ACTION_INPUT_METHOD_SETTINGS, shadowOf(a).nextStartedActivity.action)
            a.tap("Not now")
            assertTrue(a.isFinishing)
        } finally { Phone.current = real }
    }

    @Test fun `a bug report holds no app names and fits a link`() {
        repeat(60) { Diag.log(ctx, "start in com.secret.chat, keyboard up. Some longer text to fill the link with, number $it") }
        val report = Diag.publicReport(ctx)
        assertTrue(report, "com.secret" !in report && "start in an app" in report)
        val link = About.issue("It stops & forgets #1\nMore", report)
        assertTrue(link.length <= 7000)
        assertEquals("It stops & forgets #1", android.net.Uri.parse(link).getQueryParameter("title"))
        assertTrue(About.notes(ctx).all { it.version.startsWith("1.") && it.lines.isNotEmpty() })
    }

    @Test fun `the keyboard follows the picked theme`() {
        for ((mode, night) in listOf(Look.Mode.DARK to true, Look.Mode.LIGHT to false, Look.Mode.AUTO to null)) {
            Look.setMode(ctx, mode)
            assertEquals(night, helium314.keyboard.keyboard.KeyboardLook.picked())
        }
        Look.setMode(ctx, Look.Mode.LIGHT); Look.follow(ctx)
    }

    @Test fun `the strip says what is wrong`() {
        ready()
        val realAsk = Health.ask
        try {
            assertEquals(Health.Fix.BUBBLE, Health.now(ctx).fix)
            WhisperAccessibilityService.instance = Robolectric.buildService(WhisperAccessibilityService::class.java).get()
            Health.ask = { _, done -> done("Google didn't accept that key.") }
            Health.check(ctx, again = true) {}; idle()
            assertEquals(Health.Fix.KEY, Health.now(ctx).fix)
            Health.ask = { _, done -> done(null) }
            Health.check(ctx, again = true) {}; idle()
            assertTrue(Health.now(ctx).good != false)
            shadowOf(ctx as android.app.Application).denyPermissions(Manifest.permission.RECORD_AUDIO)
            assertEquals(Health.Fix.MICROPHONE, Health.now(ctx).fix)
        } finally {
            Health.ask = realAsk
            WhisperAccessibilityService.instance = null
        }
    }

    @Test fun `try it screen shows the practice box when ready`() {
        shadowOf(ctx as android.app.Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        prefs().edit().putString(AppPrefs.KEY_GEMINI_API_KEY, "k".repeat(39)).commit()
        val service = Robolectric.buildService(WhisperAccessibilityService::class.java).get()
        WhisperAccessibilityService.instance = service
        try {
            val a = setup(SetupActivity.Step.TRY)
            assertTrue(texts(a.window.decorView).any { it.hint?.toString() == "Tap here first" })
            shoot(a.window.decorView, "7-try-ready")
        } finally {
            WhisperAccessibilityService.instance = null
        }
    }

    @Test fun `setup and the app work without a key and still recommend one`() {
        shadowOf(ctx as android.app.Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        shadowOf(ctx.packageManager).setCanRequestPackageInstalls(true)
        WhisperAccessibilityService.instance = Robolectric.buildService(WhisperAccessibilityService::class.java).get()
        fun shows(a: android.app.Activity, text: String) = texts(a.window.decorView).any { text in it.text }
        try {
            val welcome = setup(SetupActivity.Step.WELCOME)
            assertTrue(shows(welcome, "${PhoneBackup.MODEL.sizeMb} MB"))
            shoot(welcome.window.decorView, "40-welcome-mobile-data")
            // Walking through setup never comes to a key.
            welcome.tap("Start setup"); idle()
            var steps = 0
            while (!shows(welcome, "Try it") && steps++ < 6) { welcome.tap("Keep my own keyboard"); idle() }
            assertTrue(shows(welcome, "Step 5 of 5"))
            assertTrue(shows(welcome, "One thing left"))
            FakePhoneSpeech.downloading(true)
            val waiting = setup(SetupActivity.Step.TRY)
            assertTrue(shows(waiting, "Almost there"))
            shoot(waiting.window.decorView, "41-try-downloading")
            prefs().edit().putBoolean(SetupActivity.KEY_DONE, true).commit()
            assertEquals("Getting ready to listen", Health.now(ctx).title)
            FakePhoneSpeech.downloading(false)
            assertEquals(Health.Fix.MODEL, Health.now(ctx).fix)
            FakePhoneSpeech.install(ctx)
            assertTrue(Health.now(ctx).good != false)
            val a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle()
            shoot(a.window.decorView, "42-home-no-key")
            assertTrue(shows(a, "Recommended"))
            a.tap("Google key")
            val opened = shadowOf(a).nextStartedActivity
            assertEquals("KEY", opened.getStringExtra(SetupActivity.EXTRA_STEP))
            a.tap("Speech"); idle()
            assertTrue(a.shows("Google key"))
            shootWhole(a, "43-speech-no-key")
            val key = setup(SetupActivity.Step.KEY)
            assertTrue(shows(key, "Recommended, not required"))
            shootWhole(key, "44-key")
            key.tap("Not now")
            assertTrue(key.isFinishing)
        } finally {
            FakePhoneSpeech.downloading(false)
            FakePhoneSpeech.remove(ctx)
            WhisperAccessibilityService.instance = null
        }
    }
}
