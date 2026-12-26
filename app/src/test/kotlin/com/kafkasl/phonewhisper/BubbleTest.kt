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
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).putString(DictationPrefs.KEY_START_SOUND, "OFF").commit()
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
        idle(1000)
        assertFalse(field<OrbStage>("stage").isOut)
    }

    @Test fun `a tap locks recording on by default`() {
        ready()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(200)
        assertEquals(Diag.recent(ctx), "RECORDING", state())
        assertTrue(field<OrbStage>("stage").isOut)
        // One button: the bubble is gone, and a tap on the corner mic finishes.
        assertEquals(0f, field<ViewGroup>("dockView").getChildAt(0).alpha)
        assertTrue(field<android.view.WindowManager.LayoutParams>("dockParams").flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        shootListening()
    }

    private fun shootListening() {
        val dir = System.getenv("SCREENSHOT_DIR") ?: return
        // Stop the fake microphone from overwriting the loudness being drawn.
        field<java.util.concurrent.atomic.AtomicBoolean>("recordingActive").set(false)
        Thread.sleep(200)
        for (level in listOf(0f, 0.9f)) {
            for (name in listOf("liveBarView")) {
                val v = field<View>(name)
                val w = if (name == "liveBarView") View.MeasureSpec.makeMeasureSpec(1092, View.MeasureSpec.EXACTLY) else 0
                v.measure(w, 0)
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
                val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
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

    @Test fun `reaching the limit without a backup offers the download`() {
        val m = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "googleFailed" }
        m.isAccessible = true
        m.invoke(service, 0L, "/tmp/none.wav", ShortcutStore.defaults().first(), "", "You exceeded your current quota")
        idle(200)
        val text = shown("liveBarView")
        assertTrue(text.any { it.startsWith("You've reached Google's free limit for now. A small download") })
        assertTrue(text.containsAll(listOf("Retry", "Get backup")))
        texts(field<View>("liveBarView")).first { it.text == "Get backup" }.performClick()
        assertTrue(shadowOf(service).nextStartedActivity.getBooleanExtra(PhoneBackup.EXTRA_OFFER, false))
    }

    @Test fun `the live mic draws at rest and thinking`() {
        val dir = System.getenv("SCREENSHOT_DIR")
        for (name in listOf("rest", "think")) {
            val orb = OrbView(ctx)
            orb.layout(0, 0, 276, 276)
            orb.thinking = name == "think"
            val bmp = Bitmap.createBitmap(276, 276, Bitmap.Config.ARGB_8888)
            repeat(9) { bmp.eraseColor(0); orb.draw(Canvas(bmp)); idle(30) }
            assertTrue(bmp.getPixel(138, 195) ushr 24 > 200)
            assertEquals(0, bmp.getPixel(2, 2))
            dir?.let { File(it, "14-orb-$name.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) } }
        }
    }

    @Test fun `starting again during the glide home keeps the live mic out`() {
        val wm = ctx.getSystemService(android.view.WindowManager::class.java)
        val stage = OrbStage(ctx, wm, {}, {})
        var landed = 0
        stage.goOut(1000, 1500, 150, false, 80, 1080); idle(600)
        assertTrue(stage.isStaying)
        stage.goBack(1000, 1500, 150) { landed++ }
        stage.goOut(1000, 1500, 150, false, 80, 1080); idle(1000)
        assertTrue(stage.isStaying)
        assertEquals(0, landed)
        stage.goBack(1000, 1500, 150) { landed++ }; idle(1000)
        assertFalse(stage.isOut)
        assertEquals(1, landed)
        stage.remove()
    }

    @Test fun `the bubble hides when no keyboard is open and the tile still works`() {
        ready()
        WhisperAccessibilityService::class.java.getDeclaredMethod("updateDockForKeyboard").apply { isAccessible = true }.invoke(service)
        assertEquals(View.GONE, field<View>("dockView").visibility)
        service.onTile(); idle(1000)
        assertTrue(service.isListening)
        assertTrue(field<OrbStage>("stage").isOut)
        assertEquals(View.GONE, field<View>("dockView").visibility)
        service.onTile(); idle(100)
        assertFalse(service.isListening)
    }

    @Test fun `every floating part is placed from the top of the screen`() {
        val stage = field<OrbStage>("stage")
        val parts = listOf("button", "stage").map { OrbStage::class.java.getDeclaredField(it).apply { isAccessible = true }.get(stage) as View } +
            listOf("dockView", "liveBarView").map { field<View>(it) }
        for (v in parts) assertEquals(0, (v.layoutParams as android.view.WindowManager.LayoutParams).fitInsetsTypes)
    }

    private fun swipe(v: View, dx: Float, dy: Float) {
        val t = SystemClock.uptimeMillis()
        for ((action, part) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to 0.5f, MotionEvent.ACTION_MOVE to 1f, MotionEvent.ACTION_UP to 1f)) {
            val ev = MotionEvent.obtain(t, t, action, 50 + dx * part, 50 + dy * part, 0)
            v.dispatchTouchEvent(ev); ev.recycle()
        }
    }

    @Test fun `the corner mic is the only button`() {
        val wm = ctx.getSystemService(android.view.WindowManager::class.java)
        var finished = 0
        var cancelled = 0
        val stage = OrbStage(ctx, wm, { finished++ }, { cancelled++ })
        val button = OrbStage::class.java.getDeclaredField("button").apply { isAccessible = true }.get(stage) as ViewGroup
        for (left in listOf(false, true)) {
            stage.goOut(1000, 1500, 150, left, 80, 1080)
            stage.hearing = left; stage.meter = meter()
            idle(1000)
            assertTrue(texts(button).any { it.text == if (left) "Hearing you" else "Listening" })
            shootCorner(stage, button, left)
            swipe(button, 0f, 0f)
            swipe(button, 20f, 60f)
            swipe(button, 0f, -200f)
            stage.think()
            swipe(button, 0f, 0f)
            stage.goBack(1000, 1500, 150) {}; idle(1000)
        }
        assertEquals(2, finished)
        assertEquals(2, cancelled)
        stage.remove()
    }

    /** A meter that has just heard a voice-like sound: a low note and quieter ones above it. */
    private fun meter() = SoundMeter().apply { feed(notes(180.0 to 6000, 540.0 to 3000, 1500.0 to 1200, 3000.0 to 500), 2048) }

    private fun notes(vararg parts: Pair<Double, Int>) = ByteArray(2048).also { out ->
        for (i in 0 until 1024) {
            val v = parts.sumOf { (hz, loud) -> loud * kotlin.math.sin(2 * Math.PI * hz * i / 16000) }.toInt()
            out[i * 2] = v.toByte(); out[i * 2 + 1] = (v shr 8).toByte()
        }
    }

    @Test fun `the bars show the sound itself and lie flat in silence`() {
        val meter = SoundMeter()
        meter.feed(ByteArray(2048), 2048)
        assertTrue(meter.levels.all { it == 0f })
        meter.feed(notes(200.0 to 3000), 2048)
        val low = meter.levels
        meter.feed(notes(3000.0 to 3000), 2048)
        val high = meter.levels
        assertTrue(low.take(4).max() > 0.5f && low.takeLast(3).max() < 0.2f)
        assertTrue(high.takeLast(4).max() > 0.5f && high.take(4).max() < 0.2f)
        // Steady noise from the room, such as a fan, settles to flat.
        val random = java.util.Random(1)
        val fan = SoundMeter()
        repeat(150) {
            fan.feed(ByteArray(2048).also { b -> for (i in 0 until 1024) { val v = (random.nextGaussian() * 60).toInt(); b[i * 2] = v.toByte(); b[i * 2 + 1] = (v shr 8).toByte() } }, 2048)
        }
        assertTrue(fan.levels.max() < 0.15f)
    }

    private fun shootCorner(stage: OrbStage, button: ViewGroup, left: Boolean) {
        val dir = System.getenv("SCREENSHOT_DIR") ?: return
        val w = (172 * 3); val h = 92 * 3
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp).apply { drawColor(0xFFF2F2F2.toInt()) }
        button.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        button.layout(0, 0, w, h)
        val bars = OrbStage::class.java.getDeclaredField("bars").apply { isAccessible = true }.get(stage) as WaveView
        val orb = OrbStage::class.java.getDeclaredField("orb").apply { isAccessible = true }.get(stage) as OrbView
        orb.layout(0, 0, h, h)
        repeat(20) { bars.draw(Canvas(Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888))); idle(16) }
        button.draw(c)
        if (!left) c.translate((w - h).toFloat(), 0f)
        repeat(1) { orb.draw(c) }
        File(dir, "15-corner-${if (left) "left" else "right"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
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

    @Test fun `start sounds are short, soft and end quietly`() {
        for (sound in StartSound.entries - StartSound.OFF) {
            val pcm = sound.samples()
            assertTrue(pcm.size <= StartTone.RATE / 5)
            assertTrue("${sound.name} ${pcm.max()}", pcm.max() in 1500..5500)
            assertTrue(kotlin.math.abs(pcm.first().toInt()) < 50 && kotlin.math.abs(pcm.last().toInt()) < 50)
            System.getenv("SOUND_DIR")?.let { dir ->
                val bytes = ByteArray(pcm.size * 2) { (if (it % 2 == 0) pcm[it / 2].toInt() else pcm[it / 2].toInt() shr 8).toByte() }
                File(dir, "${sound.name}.pcm").writeBytes(bytes)
            }
        }
    }

    @Test fun `the start sound respects silent, vibrate and zero volume`() {
        val audio = ctx.getSystemService(android.media.AudioManager::class.java)
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 5, 0)
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
        assertTrue(StartTone.canPlay(ctx))
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_VIBRATE
        assertFalse(StartTone.canPlay(ctx))
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_SILENT
        assertFalse(StartTone.canPlay(ctx))
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
        assertFalse(StartTone.canPlay(ctx))
    }

    @Test fun `live words go to the box and become the final text`() {
        ready()
        touch(MotionEvent.ACTION_DOWN)
        boxText = "Hi Sam."
        val box = object : TextBox {
            override fun read() = TextBox.Content(boxText, boxText.length, boxText.length)
            override fun write(text: String, cursor: Int): Boolean { boxText = text; return true }
        }
        WhisperAccessibilityService::class.java.getDeclaredField("liveTyper").apply { isAccessible = true }.set(service, LiveTyper(box))
        val live = WhisperAccessibilityService::class.java.getDeclaredMethod("onLiveWords", String::class.java).apply { isAccessible = true }
        live.invoke(service, "um see"); live.invoke(service, "um see you"); idle(200)
        assertEquals("Hi Sam. um see you", boxText)
        val finish = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "injectText" && it.parameterCount == 4 }
        finish.isAccessible = true
        finish.invoke(service, "See you.", "Inserted", false, false)
        assertEquals("Hi Sam. See you.", boxText)
    }

    private var boxText = ""
}
