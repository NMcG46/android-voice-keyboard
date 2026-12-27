package com.kafkasl.phonewhisper

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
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
class UpdaterTest {
    private val next = BuildConfig.VERSION_CODE + 1
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    @Volatile private var newest = next
    @Volatile private var percent = 100

    private fun texts(v: View): List<TextView> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v)
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun waitFor(stage: Updater.Stage) {
        val end = System.nanoTime() + 5_000_000_000
        while (Updater.state.stage != stage) {
            check(System.nanoTime() < end) { "Wanted $stage but got ${Updater.state}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        // The screen hears about a change just after the state itself changes.
        Thread.sleep(50)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun main(): MainActivity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

    private fun MainActivity.shows(text: String) = texts(window.decorView).any { text in it.text }

    private fun MainActivity.shoot(name: String) {
        val dir = System.getenv("SCREENSHOT_DIR") ?: return
        val root = window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1080, 2340)
        val bmp = Bitmap.createBitmap(1080, 1000, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Android's answer about the install that is running. */
    private fun answer(status: Int, extra: Intent.() -> Unit = {}) {
        val id = Updater.javaClass.getDeclaredField("sessionId").apply { isAccessible = true }.getInt(Updater)
        Updater.onInstallResult(ctx, Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
            .putExtra(PackageInstaller.EXTRA_STATUS, status).apply(extra))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/latest.json" -> MockResponse().setBody("""{"versionCode":$newest,"apkUrl":"https://unused.invalid/a.apk","sha256":"x","percent":$percent}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        Updater.updateUrl = server.url("/latest.json").toString()
        Updater.freshUrl = null
        Repair.working.clear() // left over from other tests
        MicKeyDictation.running = null
        Updater.confirmIntent = null
        Updater.javaClass.getDeclaredField("asked").apply { isAccessible = true }.setBoolean(Updater, false)
        Updater.visibleScreen = null
        Updater.set(ctx, Updater.State(Updater.Stage.IDLE))
        ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(SetupActivity.KEY_DONE, true).putBoolean("asked_notifications", true).commit()
        shadowOf(ctx.packageManager).setCanRequestPackageInstalls(true)
        // Already downloaded, so these tests never need a real app file from the network.
        File(ctx.cacheDir, "update-$next.apk").writeText("app")
    }

    @After fun tearDown() {
        // A check that is still running would hand its answer to the next test.
        val busy = Updater.javaClass.getDeclaredField("busy").apply { isAccessible = true }
        val end = System.nanoTime() + 5_000_000_000
        while (busy.getBoolean(Updater) && System.nanoTime() < end) Thread.sleep(5)
        server.shutdown()
        shadowOf(ctx.packageManager).setCanRequestPackageInstalls(false)
        ctx.cacheDir.listFiles()?.forEach { it.delete() }
    }

    @Test fun `the uncached address is built from the plain one`() {
        assertEquals("https://api.github.com/repos/me/app/contents/latest.json?ref=updates",
            Updater.freshUrlOf("https://raw.githubusercontent.com/me/app/updates/latest.json"))
    }

    @Test fun `the fastest speed at this resolution wins`() {
        val modes = listOf(Triple(1080, 2340, 60f), Triple(1080, 2340, 165f), Triple(1080, 2340, 120f), Triple(1440, 3120, 240f))
        assertEquals(165f, Smooth.fastest(modes[0], modes) { it }!!.third)
        assertNull(Smooth.fastest(modes[3], modes) { it })
    }

    @Test fun `opening the app shows no card for an update that installs itself`() {
        val a = main()
        waitFor(Updater.Stage.READY)
        assertTrue(!a.shows("Something new for you"))
        assertTrue("Version 1.$next is here" in Updater.state.text)
        a.shoot("11-update-ready")
    }

    @Test fun `tapping the version row installs at once`() {
        val a = main()
        waitFor(Updater.Stage.READY)
        Updater.installNow(a)
        waitFor(Updater.Stage.INSTALLING)
        Thread.sleep(300)
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, Intent("confirm.install")) }
        assertEquals("confirm.install", shadowOf(a).nextStartedActivity.action)
        assertTrue(a.shows("Something new for you"))
    }

    @Test fun `the update card shows the install instead of a button`() {
        Updater.set(ctx, Updater.State(Updater.Stage.CONFIRM, next)) // Android wanted a tap earlier
        Updater.confirmIntent = Intent("old.window")
        val a = main()
        a.shoot("14-card")
        texts(a.window.decorView).first { it.text.toString() == "Install" }.performClick()
        fun installing() {
            assertTrue(a.shows("Installing version 1.$next"))
            assertTrue(texts(a.window.decorView).none { it.text.toString() == "Install" })
        }
        installing()
        waitFor(Updater.Stage.INSTALLING)
        Thread.sleep(300)
        installing()
        assertNull("no window from the earlier try", shadowOf(a).nextStartedActivity)
        a.shoot("15-installing")
        // If Android still insists, the card goes on behind its window, and a no brings the button back.
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, Intent("confirm.install")) }
        installing()
        answer(PackageInstaller.STATUS_FAILURE_ABORTED)
        assertTrue(a.shows("Try again"))
    }

    @Test fun `updates install with nothing on screen`() {
        Updater.installQuietly(ctx)
        waitFor(Updater.Stage.INSTALLING)
        Thread.sleep(300)
        answer(PackageInstaller.STATUS_SUCCESS)
        assertEquals(0, notices())
    }

    @Test fun `an update waits while the app is open`() {
        main()
        waitFor(Updater.Stage.READY)
        Updater.installQuietly(ctx)
        assertEquals(Updater.Stage.READY, Updater.state.stage)
    }

    private fun notices() = shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.size

    @Test fun `a blocked update says why and offers another try`() {
        val a = main()
        waitFor(Updater.Stage.READY)
        Updater.installNow(a)
        waitFor(Updater.Stage.INSTALLING)
        Thread.sleep(300)
        answer(PackageInstaller.STATUS_FAILURE_BLOCKED)
        assertTrue(a.shows("Auto Blocker"))
        assertTrue(a.shows("Try again"))
        a.shoot("13-blocked")
    }

    @Test fun `when Android insists on a tap there is one notice`() {
        repeat(2) { round ->
            ctx.getSharedPreferences("updater", Context.MODE_PRIVATE).edit().remove("tried").commit()
            Updater.confirmIntent = null
            Updater.installQuietly(ctx)
            waitFor(Updater.Stage.INSTALLING)
            Thread.sleep(300)
            answer(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, Intent("confirm.install")) }
            assertEquals(1 - round, notices())
            Updater.clearNotification(ctx)
        }
        // It doesn't ask Android again right away.
        Updater.confirmIntent = null
        Updater.installQuietly(ctx)
        assertEquals(Updater.Stage.CONFIRM, Updater.state.stage)
    }

    @Test fun `without permission the card leads to the right switch`() {
        shadowOf(ctx.packageManager).setCanRequestPackageInstalls(false)
        val a = main()
        waitFor(Updater.Stage.READY)
        texts(a.window.decorView).first { it.text.toString() == "Allow updates" }.performClick()
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(a).nextStartedActivity.action)
    }

    @Test fun `news about an older attempt is ignored`() {
        Updater.set(ctx, Updater.State(Updater.Stage.READY, next))
        Updater.onInstallResult(ctx, Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, 12345)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED))
        assertEquals(Updater.Stage.READY, Updater.state.stage)
    }

    @Test fun `the newest version shows no card`() {
        newest = BuildConfig.VERSION_CODE
        val a = main()
        waitFor(Updater.Stage.CURRENT)
        assertTrue(!a.shows("Something new for you"))
        assertTrue(Updater.state.text == "You're all set with the newest version")
    }

    @Test fun `setup shows a stuck update too`() {
        Updater.set(ctx, Updater.State(Updater.Stage.FAILED, next, message = "Blocked"))
        val a = Robolectric.buildActivity(SetupActivity::class.java).setup().get()
        assertNotNull(texts(a.window.decorView).firstOrNull { it.text.toString() == "Almost there" })
        assertNull(Updater.confirmIntent)
    }

    @Test fun `a new version reaches a part of the phones first`() {
        val release = Updater.parseRelease("""{"versionCode":$next,"apkUrl":"https://a/b.apk","sha256":"x","percent":10}""")!!
        assertEquals(10, (0..99).count { Updater.isOffered(release, it, asked = false) })
        assertTrue("someone who asks gets it", Updater.isOffered(release, 99, asked = true))
        val everyone = Updater.parseRelease("""{"versionCode":$next,"apkUrl":"https://a/b.apk","sha256":"x"}""")!!
        assertEquals(100, (0..99).count { Updater.isOffered(everyone, it, asked = false) })
    }

    @Test fun `a stopped version goes to nobody, and one that is already downloaded is thrown away`() {
        percent = 0
        Updater.check(ctx, asked = true)
        waitFor(Updater.Stage.CURRENT)
        assertTrue(!Updater.hasUpdate(ctx))
    }

    @Test fun `after a failed check it waits before asking again`() {
        Updater.updateUrl = server.url("/missing.json").toString()
        File(ctx.cacheDir, "update-$next.apk").delete()
        Updater.check(ctx)
        waitFor(Updater.Stage.FAILED)
        assertTrue(Updater.untilDue(ctx) > 25 * 60_000L)
    }

    @Test fun `the keyboard alone installs an update once the screen is off`() {
        Updater.check(ctx)
        waitFor(Updater.Stage.READY)
        val screen = shadowOf(ctx.getSystemService(android.os.PowerManager::class.java))
        screen.turnScreenOn(true)
        KeyboardUpdates.installWhenAway(ctx)
        assertEquals(Updater.Stage.READY, Updater.state.stage)
        screen.turnScreenOn(false)
        KeyboardUpdates.installWhenAway(ctx)
        assertEquals(Updater.Stage.INSTALLING, Updater.state.stage)
        screen.turnScreenOn(true)
    }

    @Test fun `an update waits while missing words are on their way`() {
        Updater.check(ctx)
        waitFor(Updater.Stage.READY)
        val screen = shadowOf(ctx.getSystemService(android.os.PowerManager::class.java))
        val repair = Repair(ctx, ShortcutStore.defaultPreset(ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)), "", { null }) {}
        repair.start()
        screen.turnScreenOn(false)
        assertTrue(Repair.isWorking())
        KeyboardUpdates.installWhenAway(ctx)
        assertEquals(Updater.Stage.READY, Updater.state.stage)
        repair.stop()
        KeyboardUpdates.installWhenAway(ctx)
        assertEquals(Updater.Stage.INSTALLING, Updater.state.stage)
        screen.turnScreenOn(true)
    }
}
