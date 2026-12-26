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
import org.junit.Assert.assertNotNull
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
        val a = setup(SetupActivity.Step.WORDS)
        SetupLinks.open(a, *SetupLinks.accessibility(a))
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(a).nextStartedActivity.action)
    }

    @Test fun `stage works without an answer from Android`() {
        fun stage(switch: Boolean, allow: Boolean) = RestrictedSettings.stage(null, switch, allow)
        assertEquals(RestrictedSettings.Stage.TURN_ON, stage(false, false))
        assertEquals(RestrictedSettings.Stage.ALLOW, stage(true, false))
        assertEquals(RestrictedSettings.Stage.TURN_ON, stage(true, true))
    }

    @Test fun `finishing setup opens a working main screen`() {
        setup(SetupActivity.Step.TRY).tap("Finish")
        assertTrue(SetupActivity.isDone(ctx))
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNotNull(texts(a.window.decorView).firstOrNull { it.text.toString() == "Words to recognize" })
        shoot(a.window.decorView, "8-main")
        // The whole page, with the Advanced part open.
        a.tap("Advanced")
        val page = (a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0)
        page.measure(View.MeasureSpec.makeMeasureSpec(page.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
        shoot(page, "8-main-all")
        a.tap("Focus on my voice")
        assertEquals(false, DictationPrefs.focusVoice(prefs()))
        a.tap("Start sound")
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().window!!.decorView
        dialog.measure(View.MeasureSpec.makeMeasureSpec(a.window.decorView.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        dialog.layout(0, 0, dialog.measuredWidth, dialog.measuredHeight)
        shoot(dialog, "8-dialog")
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
}
