package com.kafkasl.phonewhisper

import android.Manifest
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w384dp-h800dp-xxhdpi")
class BubbleTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    private val service = Robolectric.buildService(WhisperAccessibilityService::class.java).create().get()

    init {
        Updater.updateUrl = "http://127.0.0.1:1/none"
        WhisperAccessibilityService::class.java.getDeclaredMethod("showOverlays").apply { isAccessible = true }.invoke(service)
        idle()
    }

    @After fun tearDown() { WhisperAccessibilityService.instance = null }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun <T> field(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return WhisperAccessibilityService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(service) as T
    }

    private fun touch(action: Int) {
        val now = SystemClock.uptimeMillis()
        val ev = MotionEvent.obtain(now, now, action, 5f, 5f, 0)
        field<ViewGroup>("dockView").getChildAt(0).dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun state() = field<Any>("state").toString()

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun shown(view: String) = field<View>(view).let { root ->
        if (root.visibility == View.VISIBLE) texts(root).filter { it.isShown || it.visibility == View.VISIBLE }.map { it.text.toString() }
        else emptyList()
    }

    private fun ready() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).putBoolean(DictationPrefs.KEY_START_TONE, false).commit()
    }

    @Test fun `pressing without microphone access says so and opens that step`() {
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(200)
        assertTrue(shown("feedbackView").containsAll(listOf("The microphone isn't allowed yet", "Fix it")))
        texts(field<View>("feedbackView")).first { it.text == "Fix it" }.performClick()
        val opened = shadowOf(service).nextStartedActivity
        assertEquals("MICROPHONE", opened.getStringExtra(SetupActivity.EXTRA_STEP))
    }

    @Test fun `pressing without a key says so`() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        touch(MotionEvent.ACTION_DOWN); idle(200)
        assertTrue("Your Google key isn't saved yet" in shown("feedbackView"))
    }

    @Test fun `tap only waits for the finger to lift`() {
        ready()
        prefs.edit().putString(DictationPrefs.KEY_TRIGGER, "TAP").commit()
        touch(MotionEvent.ACTION_DOWN); idle(500)
        assertEquals("IDLE", state())
        touch(MotionEvent.ACTION_UP)
        assertEquals("RECORDING", state())
    }

    @Test fun `hold only ignores a quick tap`() {
        ready()
        prefs.edit().putString(DictationPrefs.KEY_TRIGGER, "HOLD").commit()
        touch(MotionEvent.ACTION_DOWN)
        assertEquals("RECORDING", state())
        touch(MotionEvent.ACTION_UP); idle(200)
        assertEquals("IDLE", state())
        assertTrue("Hold the bubble while you talk" in shown("feedbackView"))
    }

    @Test fun `a tap locks recording on by default`() {
        ready()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(200)
        assertEquals(Diag.recent(ctx), "RECORDING", state())
        assertEquals(View.VISIBLE, field<View>("bubbleWave").visibility)
        assertEquals(View.VISIBLE, field<View>("panelWave").visibility)
        shootListening()
    }

    private fun shootListening() {
        val dir = System.getenv("SCREENSHOT_DIR") ?: return
        // Stop the fake microphone from overwriting the loudness being drawn.
        field<java.util.concurrent.atomic.AtomicBoolean>("recordingActive").set(false)
        Thread.sleep(200)
        for (level in listOf(0f, 0.9f)) {
            for (name in listOf("liveBarView", "dockView")) {
                val v = field<View>(name)
                val w = if (name == "liveBarView") View.MeasureSpec.makeMeasureSpec(1092, View.MeasureSpec.EXACTLY) else 0
                v.measure(w, 0)
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
                val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                field<WaveView>("bubbleWave").level = level
                field<WaveView>("panelWave").level = level
                repeat(12) { bmp.eraseColor(0); v.draw(Canvas(bmp)); idle(30) }
                File(dir, "10-$name-${if (level > 0) "loud" else "quiet"}.png").outputStream()
                    .use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    @Test fun `waves follow loudness`() {
        fun pcm(amplitude: Int) = ByteArray(2048) { i ->
            val v = if ((i / 2 / 20) % 2 == 0) amplitude else -amplitude
            (if (i % 2 == 0) v else v shr 8).toByte()
        }
        assertEquals(0f, WaveView.levelOf(pcm(0), 0, 2048))
        val quiet = WaveView.levelOf(pcm(400), 0, 2048)
        val loud = WaveView.levelOf(pcm(4000), 0, 2048)
        assertTrue(quiet > 0.1f && loud > quiet + 0.3f)
        assertEquals(4000, SelfCheck.peakOf(pcm(4000), 2048))
    }

    @Test fun `a failed dictation explains itself and offers the key fix`() {
        val m = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "enterOfflineRetryState" }
        m.isAccessible = true
        m.invoke(service, "/tmp/none.wav", ShortcutStore.defaults().first(), "", "API key not valid. Please pass a valid API key.",
            "Didn't work · Recording saved")
        idle(200)
        val text = shown("liveBarView")
        assertTrue(text.contains("Google didn't accept your key. Paste a new one."))
        assertTrue(text.containsAll(listOf("Copy report", "Fix key")))
        assertFalse("Retry" in text)
        val bar = field<View>("liveBarView")
        System.getenv("SCREENSHOT_DIR")?.let { dir ->
            bar.measure(View.MeasureSpec.makeMeasureSpec(1092, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            bar.layout(0, 0, bar.measuredWidth, bar.measuredHeight)
            val bmp = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)
            bar.draw(Canvas(bmp))
            File(dir, "9-error.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun `with no text box the words are copied`() {
        val m = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "injectText" && it.parameterCount == 4 }
        m.isAccessible = true
        m.invoke(service, "Hello there", "Inserted", false, false)
        idle(200)
        assertEquals("Hello there", ctx.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        assertTrue("Copied. Paste it wherever you like." in shown("feedbackView"))
    }

    @Test fun `the report leaves out keys and words`() {
        val key = "AIza" + "x".repeat(35)
        prefs.edit().putString(AppPrefs.KEY_GEMINI_API_KEY, key).putString(DictationPrefs.KEY_WORDS, "Secret Name").commit()
        Diag.log(ctx, "live error: bad key $key at https://host/?key=abcdef123")
        val report = Diag.report(ctx)
        assertFalse(key in report)
        assertFalse("abcdef123" in report)
        assertFalse("Secret Name" in report)
        assertTrue("Google key saved: yes" in report)
    }

    @Test fun `start tone is short, audible and ends quietly`() {
        val pcm = StartTone.samples()
        assertTrue(pcm.size < 48000 / 4)
        assertTrue(pcm.max() in 3000..20000)
        assertTrue(kotlin.math.abs(pcm.last().toInt()) < 300)
    }
}
