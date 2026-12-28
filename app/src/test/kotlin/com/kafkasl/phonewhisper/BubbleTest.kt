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
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w384dp-h800dp-xxhdpi")
class BubbleTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    init { PhoneBackup.isFree = { false }; org.robolectric.shadows.ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false) }
    private val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    private val service = Robolectric.buildService(WhisperAccessibilityService::class.java).create().get()

    init {
        // Frames come as time passes, as on a real 120 Hz screen. By default every frame moves the clock on instead,
        // so bars that follow the sound would never let it rest.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        // The pretend microphone takes as long as a real one. By default it never waits, and fills the disk.
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                Thread.sleep(sizeInBytes / 32L)
                return sizeInBytes
            }
        } }
        Updater.updateUrl = "http://127.0.0.1:1/none"
        Updater.freshUrl = null
        WhisperAccessibilityService::class.java.getDeclaredMethod("showOverlays").apply { isAccessible = true }.invoke(service)
        idle()
    }

    @After fun tearDown() {
        // Ends a dictation that a test left open. Its bars would otherwise go on moving through the next test.
        service.onDestroy()
        idle()
        FakePhoneSpeech.remove(ctx)
    }

    /** Lets [ms] pass one frame at a time, because a frame only comes when the clock moves. */
    private fun idle(ms: Long = 0) {
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        for (passed in 0 until ms step FRAME_MS) looper.idleFor(Duration.ofMillis(minOf(FRAME_MS, ms - passed)))
    }

    private companion object { const val FRAME_MS = 8L }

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

    /** The words in the pill, if it holds any. */
    private fun hint(): List<String> {
        val stage = field<OrbStage>("stage")
        fun part(name: String): Any? = OrbStage::class.java.getDeclaredField(name).apply { isAccessible = true }.get(stage)
        if (!stage.isStaying || part("saying") != true) return emptyList()
        return listOf("leftWords", "rightWords").map { (part(it) as TextView).text.toString() }
    }

    private fun tapPill() {
        val stage = field<OrbStage>("stage")
        (OrbStage::class.java.getDeclaredField("button").apply { isAccessible = true }.get(stage) as View).performClick()
        idle(100)
    }

    private fun ready() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).putString(DictationPrefs.KEY_START_SOUND, "OFF").commit()
        FakePhoneSpeech.install(ctx)
    }

    @Test fun `pressing without microphone access says so and opens that step`() {
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(200)
        assertEquals(listOf("Mic is off", "Tap to fix"), hint())
        tapPill()
        val opened = shadowOf(service).nextStartedActivity
        assertEquals("MICROPHONE", opened.getStringExtra(SetupActivity.EXTRA_STEP))
    }

    @Test fun `pressing without a key or a speech download says so`() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        touch(MotionEvent.ACTION_DOWN); idle(200)
        assertEquals(listOf("Download needed", "Tap to get it"), hint())
        touch(MotionEvent.ACTION_UP); idle(9000)
        assertFalse(field<OrbStage>("stage").isOut)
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
        assertTrue(hint().isEmpty())
        idle(1000)
        assertFalse(field<OrbStage>("stage").isOut)
    }

    @Test fun `a tap locks recording on by default`() {
        ready()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(200)
        assertEquals(Diag.recent(ctx), "RECORDING", state())
        assertTrue(field<OrbStage>("stage").isOut)
        // A red cross stays where the bubble was, and takes taps.
        assertEquals("Stop and keep the words", field<View>("micButton").contentDescription)
        assertEquals(1f, field<ViewGroup>("dockView").getChildAt(0).alpha)
        assertTrue(field<android.view.WindowManager.LayoutParams>("dockParams").flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0)
        System.getenv("SCREENSHOT_DIR")?.let { dir ->
            idle(400)
            val v = field<View>("dockView")
            v.measure(0, 0); v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF202124.toInt()) }
            v.draw(Canvas(bmp))
            File(dir, "17-cross.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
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
        m.invoke(service, "/tmp/none.wav", ShortcutStore.defaults().first(), "", "API key not valid. Please pass a valid API key.")
        idle(200)
        assertEquals(listOf("Key problem", "Tap to fix"), hint())
        tapPill(); idle(1000)
        assertEquals("KEY", shadowOf(service).nextStartedActivity.getStringExtra(SetupActivity.EXTRA_STEP))
        assertEquals("IDLE", state())
        assertFalse(field<OrbStage>("stage").isOut)
        // Left alone, it goes away by itself and keeps the recording.
        m.invoke(service, "/tmp/none.wav", ShortcutStore.defaults().first(), "", "Unable to resolve host")
        idle(200)
        assertEquals(listOf("Offline", "Tap to retry"), hint())
        idle(9000)
        assertEquals("IDLE", state())
        assertFalse(field<OrbStage>("stage").isOut)
        assertTrue(RecordingStore.listClips(ctx).isNotEmpty())
    }

    @Test fun `a bump closes without a word`() {
        val m = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "enterOfflineRetryState" }
        m.isAccessible = true
        m.invoke(service, "/tmp/none.wav", ShortcutStore.defaults().first(), "", "no speech heard")
        idle(1000)
        assertTrue(hint().isEmpty())
        assertEquals("IDLE", state())
        ready()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(300)
        assertEquals("RECORDING", state())
        tapPill(); idle(2500)
        assertTrue(hint().isEmpty())
        assertEquals("IDLE", state())
        assertFalse(field<OrbStage>("stage").isOut)
    }

    @Test fun `reaching the limit without a backup offers the download`() {
        val m = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "googleFailed" }
        m.isAccessible = true
        m.invoke(service, 0L, "/tmp/none.wav", ShortcutStore.defaults().first(), "", "You exceeded your current quota")
        idle(200)
        assertEquals(listOf("Limit reached", "Tap to fix"), hint())
        tapPill()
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
        stage.goOut(1000, 1500, 150); idle(600)
        assertTrue(stage.isStaying)
        stage.goBack(1000, 1500, 150) { landed++ }
        stage.goOut(1000, 1500, 150); idle(1000)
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
            field<View>("dockView")
        for (v in parts) assertEquals(0, (v.layoutParams as android.view.WindowManager.LayoutParams).fitInsetsTypes)
    }

    private fun swipe(v: View, dx: Float, dy: Float) {
        val t = SystemClock.uptimeMillis()
        for ((action, part) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to 0.5f, MotionEvent.ACTION_MOVE to 1f, MotionEvent.ACTION_UP to 1f)) {
            val ev = MotionEvent.obtain(t, t, action, 50 + dx * part, 50 + dy * part, 0)
            v.dispatchTouchEvent(ev); ev.recycle()
        }
    }

    @Test fun `the pill is the only button`() {
        val wm = ctx.getSystemService(android.view.WindowManager::class.java)
        var finished = 0
        var cancelled = 0
        val stage = OrbStage(ctx, wm, { finished++ }, { cancelled++ })
        val button = OrbStage::class.java.getDeclaredField("button").apply { isAccessible = true }.get(stage) as View
        for (round in 1..2) {
            stage.goOut(1000, 1500, 150); idle(1000)
            assertEquals(View.VISIBLE, button.visibility)
            swipe(button, 0f, 0f)
            swipe(button, 20f, 60f)
            swipe(button, 0f, 300f)
            stage.think()
            swipe(button, 0f, 0f)
            stage.goBack(1000, 1500, 150) {}; idle(1000)
        }
        assertEquals(2, finished)
        assertEquals(2, cancelled)
        stage.remove()
    }

    @Test fun `the pill hugs the camera on any phone`() {
        fun R(l: Int, t: Int, r: Int, b: Int) = android.graphics.Rect(l, t, r, b)
        fun check(width: Int, dp: Float, hole: android.graphics.Rect, size: Island.Size): Island {
            val isle = Island(width, hole, dp, size)
            val about = "$width $hole $size ${isle.pill}"
            assertTrue(about, isle.pill.left >= 0 && isle.pill.right <= width && isle.pill.top >= 0 && isle.pill.contains(isle.seed))
            // Only slightly thicker than the hole.
            assertTrue(about, isle.pill.height() <= maxOf(isle.seed.height() + 7 * dp, 31 * dp))
            // Nothing is drawn where the camera is.
            val mic = android.graphics.RectF(isle.micX - isle.micSize / 2, isle.pill.top, isle.micX + isle.micSize / 2, isle.pill.bottom)
            for (part in listOf(mic, isle.bars, isle.firstWords, isle.lastWords)) {
                assertFalse(about, android.graphics.RectF.intersects(part, isle.seed))
                assertTrue(about, part.width() > 0 && part.left >= isle.pill.left && part.right <= isle.pill.right)
            }
            assertTrue(about, mic.right < isle.bars.left && isle.firstWords.right <= isle.lastWords.left)
            return isle
        }
        for (size in Island.Size.entries) {
            // A middle hole, reported as the hole alone or as the strip above it, at S23+ and Ultra sizes.
            for ((width, dp, hole) in listOf(
                Triple(1080, 2.8125f, R(505, 30, 575, 100)), Triple(1080, 2.8125f, R(500, 0, 580, 118)),
                Triple(1440, 3.5f, R(681, 40, 759, 118)), Triple(1080, 2.8125f, R(510, 32, 569, 91)), Triple(1080, 2.8125f, R(499, 0, 581, 110)))) {
                assertEquals(hole.exactCenterX(), check(width, dp, hole, size).pill.centerX(), 1f)
            }
            // Holes in either corner.
            assertTrue(check(1080, 2.625f, R(40, 30, 120, 110), size).micX > 120)
            assertTrue(check(1080, 2.625f, R(960, 30, 1040, 110), size).bars.right < 960)
        }
        val none = Island(2340, null, 3f)
        assertEquals(1170f, none.pill.centerX(), 1f)
        assertTrue(none.pill.top >= 0 && none.micX + none.micSize / 2 < none.bars.left)
        // Below a wide notch, not behind it.
        assertTrue(Island(1080, R(340, 0, 740, 100), 3f).pill.top > 100)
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

    @Test fun `the pill grows and shows the sound`() {
        val dir = System.getenv("SCREENSHOT_DIR") ?: return
        val stage = OrbStage(ctx, ctx.getSystemService(android.view.WindowManager::class.java), {}, {})
        val layer = OrbStage::class.java.getDeclaredField("stage").apply { isAccessible = true }.get(stage) as View
        fun lay() {
            layer.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
            layer.layout(0, 0, 1080, 2340)
        }
        lay()
        stage.goOut(980, 700, 129); idle(20); lay()
        for (frame in 0..5) {
            if (frame == 4) stage.meter = meter()
            val bmp = Bitmap.createBitmap(1080, 800, Bitmap.Config.ARGB_8888)
            repeat(if (frame > 3) 12 else 1) { bmp.eraseColor(0xFFF2F2F2.toInt()); layer.draw(Canvas(bmp)); idle(8) }
            File(dir, "15-pill-$frame.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            idle(110)
        }
        // The tap on stop: the ring changes color, the bars sink and the pill closes in.
        for (frame in 0..9) {
            if (frame == 0) stage.think()
            if (frame == 6) stage.goBack(980, 700, 129) {}
            lay()
            val bmp = Bitmap.createBitmap(1080, 800, Bitmap.Config.ARGB_8888)
            repeat(5) { bmp.eraseColor(0xFFF2F2F2.toInt()); layer.draw(Canvas(bmp)); idle(8) }
            File(dir, "18-stop-$frame.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        for ((n, words) in listOf("Limit reached" to "Tap to retry", "Mic is off" to "Tap to fix").withIndex()) {
            stage.hint(words.first, words.second); idle(1200); lay()
            val bmp = Bitmap.createBitmap(1080, 300, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(0xFFF2F2F2.toInt()); layer.draw(Canvas(bmp))
            File(dir, "16-hint-$n.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        stage.remove()
    }

    @Test fun `the keyboard borrows the pill and gives it back`() {
        val stage = field<OrbStage>("stage")
        val owner = Any()
        var stops = 0
        service.lendPill(owner, SoundMeter()) { stops++ }
        idle(600)
        assertTrue(stage.isStaying)
        assertNotNull(stage.meter)
        // The bubble's own refresh leaves it alone.
        WhisperAccessibilityService::class.java.getDeclaredMethod("updateDockVisuals").apply { isAccessible = true }.invoke(service)
        idle(600)
        assertTrue(stage.isStaying)
        (OrbStage::class.java.getDeclaredField("button").apply { isAccessible = true }.get(stage) as View).performClick()
        assertEquals(1, stops)
        service.lentPillThinks(owner)
        service.returnPill(Any())
        idle(600)
        assertTrue(stage.isStaying)
        service.returnPill(owner)
        idle(900)
        assertFalse(stage.isOut)
    }

    @Test fun `with no text box the words are copied`() {
        val m = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "injectText" }
        m.isAccessible = true
        m.invoke(service, "Hello there")
        idle(200)
        assertEquals("Hello there", ctx.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        assertEquals(listOf("Copied", "Paste it"), hint())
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
            assertTrue(pcm.size <= StartTone.RATE * 3 / 10)
            assertTrue("${sound.name} ${pcm.max()}", pcm.max() in 6000..13000)
            assertTrue(kotlin.math.abs(pcm.first().toInt()) < 50 && kotlin.math.abs(pcm.last().toInt()) < 50)
            System.getenv("SOUND_DIR")?.let { dir ->
                val bytes = ByteArray(pcm.size * 2) { (if (it % 2 == 0) pcm[it / 2].toInt() else pcm[it / 2].toInt() shr 8).toByte() }
                File(dir, "${sound.name}.pcm").writeBytes(bytes)
            }
        }
    }

    @Test fun `a touch on the mic plays its sound once, and the dictation carries on with it`() {
        val audio = ctx.getSystemService(android.media.AudioManager::class.java)
        audio.setStreamVolume(android.media.AudioManager.STREAM_SYSTEM, 5, 0)
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
        prefs.edit().remove(DictationPrefs.KEY_START_SOUND).commit()
        assertEquals(StartSound.KALIMBA, DictationPrefs.startSound(prefs))
        StartTone.touched(ctx)
        val first = StartTone.play(ctx)
        assertFalse(Diag.recent(ctx), first.over)
        // Only the dictation that the finger started takes it over. The next one has its own.
        assertTrue(StartTone.play(ctx) !== first)
        val end = System.nanoTime() + 5_000_000_000
        while (!first.over && System.nanoTime() < end) Thread.sleep(5)
        assertTrue(first.over)
    }

    @Test fun `the start sound is a system sound, and stays quiet on silent, on vibrate and over Bluetooth`() {
        val audio = ctx.getSystemService(android.media.AudioManager::class.java)
        audio.setStreamVolume(android.media.AudioManager.STREAM_SYSTEM, 5, 0)
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
        // Music has nothing to do with it.
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
        assertTrue(StartTone.canPlay(ctx))
        for (mode in listOf(android.media.AudioManager.RINGER_MODE_VIBRATE, android.media.AudioManager.RINGER_MODE_SILENT)) {
            audio.ringerMode = mode
            assertFalse(StartTone.canPlay(ctx))
        }
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
        val headset = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder().setType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        org.robolectric.Shadows.shadowOf(audio).setOutputDevices(listOf(headset))
        assertFalse(StartTone.canPlay(ctx))
        assertTrue(StartTone.play(ctx).over)
        org.robolectric.Shadows.shadowOf(audio).setOutputDevices(emptyList())
        assertTrue(StartTone.canPlay(ctx))
        audio.setStreamVolume(android.media.AudioManager.STREAM_SYSTEM, 0, 0)
        assertFalse(StartTone.canPlay(ctx))
    }

    @Test fun `the start sound never gets loud`() {
        // Phone volume plus what the sound is turned down by, in dB.
        fun heard(volume: Float) = volume + 20 * kotlin.math.log10(StartTone.gainFor(volume))
        for (volume in listOf(0f, -3f, -10f, -18f)) assertEquals(-18f, heard(volume), 0.01f)
        assertEquals(-30f, heard(-30f), 0.01f)
        assertTrue(StartTone.gainFor(Float.NaN) < 0.13f)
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
        live.invoke(service, "um see"); live.invoke(service, "um see you"); idle(200); Thread.sleep(200); idle(200)
        assertEquals("Hi Sam. um see you", boxText)
        val finish = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "injectText" }
        finish.isAccessible = true
        finish.invoke(service, "See you.")
        assertEquals("Hi Sam. See you.", boxText)
    }

    @Test fun `the red cross stops and keeps the words`() {
        ready()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(500)
        boxText = ""
        val box = object : TextBox {
            override fun read() = TextBox.Content(boxText, boxText.length, boxText.length)
            override fun write(text: String, cursor: Int): Boolean { boxText = text; return true }
        }
        val typer = LiveTyper(box).also { it.update("See you at six") }
        WhisperAccessibilityService::class.java.getDeclaredField("liveTyper").apply { isAccessible = true }.set(service, typer)
        WhisperAccessibilityService::class.java.getDeclaredField("lastLiveDraftText").apply { isAccessible = true }.set(service, "See you at six")
        WhisperAccessibilityService::class.java.getDeclaredField("audioPeak").apply { isAccessible = true }.set(service, 900)
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
        assertFalse(field<java.util.concurrent.atomic.AtomicBoolean>("recordingActive").get())
        // The words stay put, and the full stop comes once the phone has read the last bit of sound.
        assertTrue(boxText, boxText.startsWith("See you at six"))
        waitForBox("See you at six.")
    }

    @Test fun `the bubble finds the strip above the keys on any keyboard`() {
        fun keys(top: Int, count: Int) = List(count) { android.graphics.Rect(it * 100, top, it * 100 + 90, top + 130) }
        val dp = 2.8125f
        // Gboard: a toolbar with a few buttons, then rows of ten.
        assertEquals(1500, KeyboardSpot.firstRow(keys(1500, 10) + keys(1364, 6) + keys(1650, 9), dp))
        assertNull(KeyboardSpot.firstRow(keys(1364, 6), dp))
        val size = (50 * dp).toInt()
        assertTrue(KeyboardSpot.offset(1364, 1504, null, size, dp) in -4..2)
        // No strip: above the keys, and above the message box and its send button.
        val box = android.graphics.Rect(40, 1200, 900, 1340)
        assertTrue(1364 + KeyboardSpot.offset(1364, 1370, box, size, dp) + size < 1200)
        assertTrue(1364 + KeyboardSpot.offset(1364, 1370, null, size, dp) + size < 1364)
        assertEquals(2, KeyboardSpot.offset(1364, null, box, size, dp))
    }

    /** Ends a dictation whose live words are in the box, with a cleanup service that answers after [delayMs]. */
    private fun finishWith(answer: String, delayMs: Long, during: () -> Unit = {}) {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.enqueue(okhttp3.mockwebserver.MockResponse().setHeadersDelay(delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .setBody("""{"choices":[{"message":{"content":"$answer"}}]}"""))
        ready()
        prefs.edit().putString(AppPrefs.KEY_CLEANUP_BASE_URL, server.url("/").toString())
            .putString(AppPrefs.KEY_GEMINI_API_KEY, "k").commit()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(100)
        boxText = ""
        val box = object : TextBox {
            override fun read() = TextBox.Content(boxText, boxText.length, boxText.length)
            override fun write(text: String, cursor: Int): Boolean { boxText = text; return true }
        }
        fun set(name: String, value: Any) =
            WhisperAccessibilityService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
        val typer = LiveTyper(box).also { it.update("um see you to five no six") }
        set("liveTyper", typer)
        set("onPhone", false)
        field<java.util.concurrent.atomic.AtomicBoolean>("recordingActive").set(false)
        val done = WhisperAccessibilityService::class.java.declaredMethods.first { it.name == "onStage1Complete" }
        done.isAccessible = true
        done.invoke(service, field<java.util.concurrent.atomic.AtomicLong>("sessionGen").get(), "um see you at five no six",
            ShortcutStore.defaults().first(), null, true)
        assertEquals("IDLE", state())
        assertFalse(boxText, boxText.contains("um", ignoreCase = true))
        during()
        server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
        Thread.sleep(delayMs + 300)
        idle(100)
        server.shutdown()
    }

    @Test fun `the words are there at once and get tidier quietly`() {
        finishWith("See you at six.", 200)
        assertEquals("See you at six.", boxText)
        assertTrue(hint().isEmpty())
    }

    @Test fun `a message that was already sent is left alone`() {
        finishWith("See you at six.", 200) { boxText = "" }
        assertEquals("", boxText)
        assertTrue(hint().isEmpty())
    }

    @Test fun `typing after the words wins over the tidier version`() {
        var typed = ""
        finishWith("See you at six.", 200) { boxText += " ok"; typed = boxText }
        assertEquals(typed, boxText)
    }

    @Test fun `talking again at once keeps the first words`() {
        var quick = ""
        finishWith("See you at six.", 200) {
            quick = boxText
            idle(600)
            touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
            assertEquals("RECORDING", state())
        }
        assertEquals(quick, boxText)
    }

    /** Stops a dictation with [heard] in the box, then lets [then] play out what the speech service did. */
    private fun afterLongTalk(heard: String, then: (call: (String, Array<Any?>) -> Unit) -> Unit) {
        ready()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); idle(100)
        boxText = "Hi Sam."
        val box = object : TextBox {
            override fun read() = TextBox.Content(boxText, boxText.length, boxText.length)
            override fun write(text: String, cursor: Int): Boolean { boxText = text; return true }
        }
        fun set(name: String, value: Any) =
            WhisperAccessibilityService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
        set("liveTyper", LiveTyper(box).also { it.update(heard) })
        set("lastLiveDraftText", heard)
        then { name, args ->
            WhisperAccessibilityService::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
                .apply { isAccessible = true }.invoke(service, *args)
        }
        idle(9000)
        // The phone's own reading runs on another thread, in real time.
        val end = System.nanoTime() + 5_000_000_000
        while (state() == "POLISHING" && System.nanoTime() < end) { idle(100); Thread.sleep(10) }
    }

    @Test fun `a long message stays in the box whatever goes wrong`() {
        val long = (1..90).joinToString(" ") { "word$it" }
        val preset = ShortcutStore.defaults().first()
        val gen = { field<java.util.concurrent.atomic.AtomicLong>("sessionGen").get() }
        val ways = mapOf<String, ((String, Array<Any?>) -> Unit) -> Unit>(
            "short result" to { call -> call("onStage1Complete", arrayOf(gen(), "word1 were2", preset, null, true)) },
            "empty result" to { call -> call("resetToIdle", arrayOf("I didn't hear any words.")) },
            "nothing heard" to { call -> call("enterOfflineRetryState", arrayOf("/tmp/none.wav", preset, "", "no speech heard")) },
            "offline" to { call -> call("enterOfflineRetryState", arrayOf("/tmp/none.wav", preset, "", "Unable to resolve host")) },
        )
        for ((way, happens) in ways) {
            afterLongTalk(long) { happens(it) }
            assertTrue("$way: $boxText", boxText.startsWith("Hi Sam.") && boxText.contains("word1 ", ignoreCase = true) && "word90" in boxText)
            assertEquals(way, "IDLE", state())
        }
    }

    /** A dictation cut off after [heard], with a speech service that fails at first and then knows all of it. */
    private fun cutOff(heard: String, all: String, meanwhile: () -> Unit = {}) {
        val server = okhttp3.mockwebserver.MockWebServer()
        val realRest = GeminiLiveClient.restBase
        val realWaits = Repair.waits
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            var asked = 0
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = when {
                "chat/completions" in request.path!! -> okhttp3.mockwebserver.MockResponse().setResponseCode(500)
                asked++ < 2 -> okhttp3.mockwebserver.MockResponse().setResponseCode(503)
                else -> okhttp3.mockwebserver.MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"$all"}]}}]}""")
            }
        }
        try {
            GeminiLiveClient.restBase = server.url("/models").toString()
            Repair.waits = List(5) { 50L }
            prefs.edit().putString(AppPrefs.KEY_GEMINI_API_KEY, "k").putString(AppPrefs.KEY_CLEANUP_BASE_URL, server.url("/c").toString()).commit()
            afterLongTalk(heard) { call ->
                WhisperAccessibilityService::class.java.getDeclaredField("onPhone").apply { isAccessible = true }.set(service, false)
                prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, false).commit()
                FakePhoneSpeech.remove(ctx)
                // The test microphone hears nobody, but this is about someone who did speak.
                WhisperAccessibilityService::class.java.getDeclaredField("voiceFocus").apply { isAccessible = true }.set(service, null)
                val wav = File(ctx.cacheDir, "cut.wav").apply { writeBytes(ByteArray(44 + 32000)) }
                call("enterOfflineRetryState", arrayOf(wav.path, ShortcutStore.defaults().first(), "", "Unable to resolve host"))
            }
            meanwhile()
            repeat(60) { Thread.sleep(50); idle(100) }
        } finally {
            GeminiLiveClient.restBase = realRest
            Repair.waits = realWaits
            server.shutdown()
        }
    }

    private val start = "I will bring the big ladder over"
    private val all = "$start on Thursday morning before nine so leave the gate open"

    @Test fun `missing words are filled in by themselves`() {
        cutOff(start, all) { assertTrue(boxText, start in boxText) }
        assertTrue(boxText, boxText.startsWith("Hi Sam. $all"))
        assertTrue(hint().isEmpty())
        assertEquals("IDLE", state())
    }

    @Test fun `missing words are filled in around what was typed since`() {
        cutOff(start, all) { boxText += " Thanks!" }
        assertTrue(boxText, boxText.startsWith("Hi Sam. $all") && boxText.endsWith(" Thanks!"))
    }

    @Test fun `a sent message is not filled in`() {
        cutOff(start, all) { boxText = "" }
        assertEquals("", boxText)
    }

    @Test fun `words come by themselves when nothing was heard live`() {
        cutOff("", all)
        assertTrue(boxText, boxText.startsWith("Hi Sam. $all"))
        assertEquals("IDLE", state())
    }

    @Test fun `an answer that nobody spoke is never typed`() {
        for (said in listOf("No speech", "NO_SPEECH", "(no speech detected)", NotSpeech.MARK)) {
            cutOff("", said)
            assertTrue("$said: $boxText", !boxText.contains("spe", ignoreCase = true) && !boxText.contains("NOBODY"))
            assertEquals("IDLE", state())
        }
    }

    @Test fun `words on screen stay when Google says nobody spoke`() {
        cutOff(start, "NO_SPEECH")
        assertTrue(boxText, start in boxText && "SPEECH" !in boxText)
    }

    @Test fun `stopping in the middle of a word keeps everything`() {
        afterLongTalk("I will bring the ladder on Thursd") {
            WhisperAccessibilityService::class.java.getDeclaredMethod("stopRecordingAndFinalize").apply { isAccessible = true }.invoke(service)
        }
        assertTrue(boxText, "ladder on Thursd" in boxText)
    }

    @Test fun `a phone that runs out of memory keeps the words`() {
        val wav = File(ctx.cacheDir, "full.wav").apply { writeBytes(ByteArray(40_000)) }
        val gen = { field<java.util.concurrent.atomic.AtomicLong>("sessionGen").get() }
        afterLongTalk("I will bring the ladder") { call ->
            PhoneBackup.readAll = { _, _ -> throw OutOfMemoryError() }
            call("transcribeLocalFromWav", arrayOf(gen(), wav, ShortcutStore.defaults().first()))
            val end = System.nanoTime() + 5_000_000_000
            while (state() == "RECORDING" && System.nanoTime() < end) { idle(100); Thread.sleep(10) }
        }
        assertTrue(boxText, "bring the ladder" in boxText)
        assertEquals("IDLE", state())
    }

    @Test fun `a swiped away dictation can still be found`() {
        afterLongTalk("I will bring the ladder") { it("cancelActiveSession", arrayOf(false, false)) }
        assertEquals("Hi Sam.", boxText)
        assertEquals("I will bring the ladder", RecordingStore.listClips(ctx).first().finalText)
    }

    @Test fun `recordings that were never listed are found`() {
        val dir = RecordingStore.recordingsDir(ctx.filesDir)
        val spokenAt = 1_700_000_000_000
        File(dir, "stray.wav").apply { writeBytes(ByteArray(44 + 64000)); setLastModified(spokenAt) }
        RecordingStore.adoptStrays(ctx.filesDir)
        val clip = RecordingStore.listClips(ctx).single { it.id == "stray" }
        assertEquals(spokenAt, clip.createdAtMs)
        assertEquals(2, clip.durationSec)
        assertEquals("RIFF", String(File(clip.wavPath).readBytes(), 0, 4))
    }

    /** Says [count] words to the bubble with no key saved, and types them into a box that already holds "Hi Sam.". */
    private fun sayWithoutKey(count: Int, during: () -> Unit = {}) {
        val sound = (0 until count).map(FakePhoneSpeech::word).fold(ByteArray(0)) { a, b -> a + b }
        val at = java.util.concurrent.atomic.AtomicInteger()
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                Thread.sleep(1)
                val from = at.getAndAdd(sizeInBytes)
                for (i in 0 until sizeInBytes) audioData[offsetInBytes + i] = sound.getOrElse(from + i) { 0 }
                return sizeInBytes
            }
        } }
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, false).remove(AppPrefs.KEY_GEMINI_API_KEY).commit()
        boxText = "Hi Sam."
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
        assertEquals("RECORDING", state())
        WhisperAccessibilityService::class.java.getDeclaredField("liveTyper").apply { isAccessible = true }.set(service, LiveTyper(object : TextBox {
            override fun read() = TextBox.Content(boxText, boxText.length, boxText.length)
            override fun write(text: String, cursor: Int): Boolean { boxText = text; return true }
        }))
        val end = System.nanoTime() + 30_000_000_000
        while (at.get() < sound.size && System.nanoTime() < end) { idle(16); Thread.sleep(2) }
        during()
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
    }

    private fun waitForBox(text: String) {
        val end = System.nanoTime() + 15_000_000_000
        while (!boxText.equals(text, ignoreCase = true) && System.nanoTime() < end) { idle(100); Thread.sleep(10) }
        assertEquals(text.lowercase(), boxText.lowercase())
    }

    @Test fun `without a key every word lands in the box`() {
        ready()
        sayWithoutKey(120) { assertTrue(boxText, "word3" in boxText) }
        waitForBox("Hi Sam. ${(0 until 120).joinToString(" ") { "word$it" }}.")
        assertEquals("IDLE", state())
    }

    @Test fun `words said during the speech download land once it is done`() {
        ready()
        FakePhoneSpeech.remove(ctx)
        FakePhoneSpeech.downloading(true)
        try {
            sayWithoutKey(30)
            idle(500)
            assertEquals("Words are saved", hint().firstOrNull())
            assertEquals("Hi Sam.", boxText)
            FakePhoneSpeech.install(ctx)
            FakePhoneSpeech.arrived()
            waitForBox("Hi Sam. ${(0 until 30).joinToString(" ") { "word$it" }}.")
        } finally { FakePhoneSpeech.downloading(false) }
    }

    private var boxText = ""
}
