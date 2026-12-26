package com.kafkasl.phonewhisper

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Dictation for someone who never added a key. Every word has to land, just as with Google. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnPhoneTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    init { PhoneBackup.isFree = { false }; org.robolectric.shadows.ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false) }
    private val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    private fun words(count: Int) = (0 until count).joinToString(" ") { "word$it" }

    @Before fun setUp() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        prefs.edit().putString(DictationPrefs.KEY_START_SOUND, "OFF").commit()
        FakePhoneSpeech.install(ctx)
    }

    @After fun tearDown() = FakePhoneSpeech.remove(ctx)

    // --- The live words by themselves ---

    private class Ear : StreamListener {
        val live: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val done = CountDownLatch(1)
        @Volatile var text = ""
        @Volatile var error = ""
        override fun onTranscriptUpdate(committed: String, interim: String) { live += "$committed $interim".trim() }
        override fun onFinalized(fullText: String) { text = fullText; done.countDown() }
        override fun onError(message: String, partialCommitted: String) { error = message; text = partialCommitted; done.countDown() }
    }

    private fun hear(count: Int, slow: Long = 0, pieces: Int = 1024, load: () -> OnPhoneLive.Reader? = {
        OnPhoneLive.Reader { Thread.sleep(slow); FakePhoneSpeech.reader.read(it) }
    }): Ear {
        val ear = Ear()
        val live = OnPhoneLive(load, ear)
        for (n in 0 until count) {
            for (chunk in FakePhoneSpeech.word(n).toList().chunked(pieces)) live.sendPcm(chunk.toByteArray())
            if (n % 4 == 0) Thread.sleep(2)
        }
        live.finish()
        assertTrue(ear.done.await(30, TimeUnit.SECONDS))
        return ear
    }

    @Test fun `every word of a long message lands once and in order`() {
        val ear = hear(300)
        assertEquals(words(300), ear.text)
        assertTrue("live words came ${ear.live.size} times", ear.live.size > 3)
        // Words that are already on screen never go away again.
        ear.live.zipWithNext { a, b -> assertTrue("$a -> $b", Heard.wordsOf(b).size >= Heard.wordsOf(a).size) }
        assertTrue(ear.live.none { "broken" in it })
    }

    @Test fun `a slow phone falls behind but loses nothing`() = assertEquals(words(200), hear(200, slow = 40).text)
    @Test fun `words said while the model loads are not lost`() =
        assertEquals(words(120), hear(120, load = { Thread.sleep(300); FakePhoneSpeech.reader }).text)
    @Test fun `a very short message lands`() = assertEquals("word0", hear(1).text)

    @Test fun `a model that breaks says so and hands over what it had`() {
        val ear = hear(100, load = { var n = 0; OnPhoneLive.Reader { if (n++ > 1) throw IllegalStateException(); FakePhoneSpeech.reader.read(it) } })
        assertTrue(ear.error.isNotEmpty())
        assertTrue(ear.text.startsWith("word0 "))
        assertEquals(Problem.SPEECH_NOT_READY, hear(3, load = { null }).error)
    }

    // --- A whole dictation, without any key ---

    private val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val listener = object : DictationSession.Listener {
        override fun onPartial(text: String) { log += "partial $text" }
        override fun onFinal(text: String, raw: String) { log += "final $text" }
        override fun onBetter(text: String) { log += "better $text" }
        override fun onNothing() { log += "nothing" }
        override fun onError(problem: Problem.Explained, canRetry: Boolean) { log += "error ${problem.text}" }
    }

    /** Says [count] words much faster than a person could, and then stays quiet. */
    private fun session(count: Int, said: CountDownLatch) = DictationSession(ctx, listener, "", "") {
        object : AudioSource {
            private var at = 0
            private val all = (0 until count).map(FakePhoneSpeech::word).fold(ByteArray(0)) { a, b -> a + b }
            override fun read(buffer: ByteArray): Int {
                Thread.sleep(1)
                buffer.fill(0)
                if (at >= all.size) { said.countDown(); return buffer.size }
                val n = minOf(buffer.size, all.size - at)
                all.copyInto(buffer, 0, at, at + n)
                at += n
                return buffer.size
            }
            override fun release() {}
        }
    }

    private fun waitFor(what: String, found: (String) -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (log.toList().any(found)) return
            Thread.sleep(5)
        }
        throw AssertionError("No $what in $log")
    }

    private fun talk(count: Int): DictationSession {
        val said = CountDownLatch(1)
        val s = session(count, said)
        assertTrue(s.start())
        val end = System.nanoTime() + 30_000_000_000
        while (said.count > 0 && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertEquals(0L, said.count)
        s.stop()
        return s
    }

    private fun allLanded(count: Int, kind: String = "final") {
        waitFor(kind) { it.startsWith("$kind ") }
        val text = log.toList().last { it.startsWith("$kind ") }.removePrefix("$kind ")
        assertEquals(words(count), text.lowercase().trimEnd('.'))
        assertTrue(text, text.startsWith("Word0") && text.endsWith("."))
    }

    @Test fun `it works out of the box without a key`() {
        assertTrue(AppPrefs.isOnPhone(prefs))
        talk(150)
        allLanded(150)
        assertTrue(log.any { it.startsWith("partial word0") })
    }

    @Test fun `a key turns Google on and staying on the phone wins over a key`() {
        prefs.edit().putString(AppPrefs.KEY_GEMINI_API_KEY, "k".repeat(39)).commit()
        assertFalse(AppPrefs.isOnPhone(prefs))
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).commit()
        assertTrue(AppPrefs.isOnPhone(prefs))
    }

    @Test fun `words said before the download is done are written once it is`() {
        FakePhoneSpeech.remove(ctx)
        FakePhoneSpeech.downloading(true)
        try {
            talk(20)
            waitFor("message") { it.startsWith("error Your words are saved") }
            assertTrue(log.none { it.startsWith("final") })
            FakePhoneSpeech.install(ctx)
            FakePhoneSpeech.arrived()
            allLanded(20)
        } finally { FakePhoneSpeech.downloading(false) }
    }

    private fun results(text: String) = android.os.Bundle().apply {
        putStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    @Test fun `Android's own recognition helps out during the download`() {
        FakePhoneSpeech.remove(ctx)
        org.robolectric.shadows.ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val ear = Ear()
        val live = PhoneBackup.listen(ctx, "en-US", ear) as BuiltInSpeech
        val phone = shadowOf(org.robolectric.shadows.ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(phone.lastRecognizerIntent.hasExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE))
        // More than fits in the pipe must not hold up the microphone.
        repeat(200) { live.sendPcm(ByteArray(1024)) }
        live.ear.onPartialResults(results("see you"))
        live.ear.onSegmentResults(results("See you at noon."))
        live.ear.onPartialResults(results("bring"))
        live.finish()
        live.ear.onSegmentResults(results("Bring lunch."))
        live.ear.onEndOfSegmentedSession()
        assertTrue(ear.done.await(1, TimeUnit.SECONDS))
        assertEquals("See you at noon. Bring lunch.", ear.text)
        assertEquals(listOf("see you", "See you at noon.", "See you at noon. bring", "See you at noon. Bring lunch."), ear.live)
        // One that never answers gives way to the recording.
        val silent = Ear()
        PhoneBackup.listen(ctx, "en-US", silent)!!.finish()
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)
        assertTrue(silent.error.isNotEmpty())
    }

    @Test fun `whoever waits for the speech model hears about it once`() {
        var told = 0
        PhoneBackup.whenReady(ctx) { told++ }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, told)
        FakePhoneSpeech.remove(ctx)
        PhoneBackup.whenReady(ctx) { told++ }.invoke()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, told)
    }
}
