package com.kafkasl.phonewhisper

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictationSessionTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    init { PhoneBackup.isFree = { false }; org.robolectric.shadows.ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false) }
    private val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    private val server = MockWebServer()
    private val realLive = GeminiLiveClient.wsEndpoint
    private val realRest = GeminiLiveClient.restBase
    @Volatile private var liveRejects = false
    @Volatile private var restBody = """{"candidates":[{"content":{"parts":[{"text":"from the recording"}]}}]}"""
    @Volatile private var released = false
    @Volatile private var cleaned = "See you Thursday."

    private val log = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val listener = object : DictationSession.Listener {
        override fun onListening() { log += "listening" }
        override fun onPartial(text: String) { log += "partial $text" }
        override fun onLevel(level: Float) { if (level > 0.5f && "loud" !in log) log += "loud" }
        override fun onHearing(hearing: helium314.keyboard.latin.voice.KeyboardDictation.Hearing) { log += "hearing $hearing" }
        override fun onWorking() { log += "working" }
        override fun onFinal(text: String, raw: String) { log += "final $text / $raw" }
        override fun onBetter(text: String) { log += "better $text" }
        override fun onNothing() { log += "nothing" }
        override fun onError(problem: Problem.Explained, canRetry: Boolean) { log += "error ${problem.text} $canRetry" }
    }

    private fun mic(amplitude: Int) = object : AudioSource {
        override fun read(buffer: ByteArray): Int {
            Thread.sleep(5)
            for (i in buffer.indices) buffer[i] = (if (i % 2 == 0) amplitude else amplitude shr 8).toByte()
            return buffer.size
        }
        override fun release() { released = true }
    }

    private fun session(amplitude: Int = 8000) = DictationSession(ctx, listener, "", "") { mic(amplitude) }

    private fun waitFor(what: String, found: (String) -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (log.toList().any(found)) return
            Thread.sleep(5)
        }
        throw AssertionError("No $what in $log")
    }

    @Before fun setUp() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.method == "HEAD" -> MockResponse()
                request.path!!.startsWith("/live") -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        when {
                            liveRejects -> webSocket.close(1007, "API key not valid.")
                            "\"setup\"" in text -> webSocket.send("""{"setupComplete":{}}""")
                            "activityEnd" in text -> webSocket.send(
                                """{"serverContent":{"inputTranscription":{"text":"um see you Thursday"},"generationComplete":true}}""")
                            "\"audio\"" in text -> webSocket.send("""{"serverContent":{"interimInputTranscription":{"text":"um see"}}}""")
                        }
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                })
                "chat/completions" in request.path!! ->
                    MockResponse().setBody("""{"choices":[{"message":{"content":"$cleaned"}}]}""")
                else -> MockResponse().setBody(restBody)
            }
        }
        GeminiLiveClient.wsEndpoint = server.url("/live").toString()
        GeminiLiveClient.restBase = server.url("/models").toString()
        prefs.edit().putString(AppPrefs.KEY_GEMINI_API_KEY, "test").putString(DictationPrefs.KEY_START_SOUND, "OFF")
            .putString(AppPrefs.KEY_CLEANUP_BASE_URL, server.url("/clean").toString()).commit()
    }

    @After fun tearDown() {
        GeminiLiveClient.wsEndpoint = realLive
        GeminiLiveClient.restBase = realRest
        server.shutdown()
    }

    private fun wavs() = java.io.File(ctx.filesDir, "recordings").listFiles { f -> f.name.endsWith(".wav") }.orEmpty().toList()

    @Test fun `the recording is on the phone while someone still talks`() {
        val s = session()
        assertTrue(s.start())
        waitFor("partial") { it == "partial um see" }
        assertTrue(wavs().single().length() > 1024)
        s.stop()
        waitFor("final") { it.startsWith("final") }
        val end = System.nanoTime() + 5_000_000_000
        while (RecordingStore.listClips(ctx).isEmpty() && System.nanoTime() < end) Thread.sleep(5)
        val clip = java.io.File(RecordingStore.listClips(ctx).single().wavPath)
        assertEquals(wavs().single().absolutePath, clip.absolutePath)
        val header = java.nio.ByteBuffer.wrap(clip.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals((clip.length() - 44).toInt(), header.getInt(40))
    }

    @Test fun `a recording of nothing is not left behind`() {
        val s = session(1)
        assertTrue(s.start())
        waitFor("listening") { it == "listening" }
        s.cancel()
        val end = System.nanoTime() + 5_000_000_000
        while ((!released || wavs().isNotEmpty()) && System.nanoTime() < end) Thread.sleep(5)
        Thread.sleep(50)
        assertEquals(emptyList<java.io.File>(), wavs())
    }

    @Test fun `speech becomes cleaned text`() {
        val s = session()
        assertTrue(s.start())
        waitFor("partial") { it == "partial um see" }
        s.stop()
        waitFor("final") { it == "final See you Thursday. / um see you Thursday" }
        assertTrue(log.containsAll(listOf("listening", "hearing HEARD", "loud", "working", "partial See you Thursday")))
        assertTrue(Diag.recent(ctx), Regex("After stop: words \\d+, cleanup by Google \\d+, total \\d+").containsMatchIn(Diag.recent(ctx)))
        assertTrue(released)
    }

    private var askedForChat = 0

    private fun sayWithChat(app: String) {
        val s = DictationSession(ctx, listener, "", app, { _, done -> askedForChat++; done("Mom\nIs Priyanka coming?") }) { mic(8000) }
        s.start()
        waitFor("partial") { it == "partial um see" }
        s.stop()
        waitFor("final") { it.startsWith("final") }
    }

    private fun sentForCleanup() = generateSequence { server.takeRequest(100, java.util.concurrent.TimeUnit.MILLISECONDS) }
        .filter { "chat/completions" in it.path!! }.joinToString { it.body.readUtf8() }

    @Test fun `the chat on screen stays on the phone unless the person turned it on`() {
        sayWithChat("some.chat")
        assertEquals(0, askedForChat)
        assertFalse("Priyanka" in sentForCleanup())
    }

    @Test fun `the chat on screen helps when the person turned it on`() {
        prefs.edit().putBoolean(DictationPrefs.KEY_READ_CHAT, true).commit()
        sayWithChat("some.chat")
        assertTrue("Priyanka" in sentForCleanup())
    }

    @Test fun `the chat is never read for a private box`() {
        prefs.edit().putBoolean(DictationPrefs.KEY_READ_CHAT, true).commit()
        sayWithChat("")
        assertEquals(0, askedForChat)
        assertFalse("Priyanka" in sentForCleanup())
    }

    @Test fun `a dropped live connection falls back to the recording`() {
        liveRejects = true
        val s = session()
        s.start()
        waitFor("sound") { it == "loud" }
        Thread.sleep(100) // Long enough to count as a word.
        s.stop()
        waitFor("final") { it.endsWith("/ from the recording") }
    }

    @Test fun `a rejected key is explained and can be retried`() {
        liveRejects = true
        restBody = """{"error":{"message":"API key not valid."}}"""
        val s = session()
        s.start()
        waitFor("sound") { it == "loud" }
        Thread.sleep(100) // Long enough to count as a word.
        s.stop()
        waitFor("error") { it == "error Google didn't accept your key. Paste a new one. true" }
        restBody = """{"candidates":[{"content":{"parts":[{"text":"second try"}]}}]}"""
        s.retry()
        waitFor("final") { it.endsWith("/ second try") }
    }

    @Test fun `words nobody said never reach the message`() {
        cleaned = "Hi Sam, see you Thursday at noon!"
        val s = session()
        s.start()
        waitFor("partial") { it == "partial um see" }
        s.stop()
        waitFor("final") { it == "final See you Thursday / um see you Thursday" }
    }

    @Test fun `a hum that is not speech gives no words`() {
        val s = session(amplitude = 12)
        s.start()
        waitFor("partial") { it.startsWith("partial") }
        s.stop()
        waitFor("nothing") { it == "nothing" }
    }

    private fun answer(text: String) = """{"candidates":[{"content":{"parts":[{"text":"$text"}]}}]}"""

    @Test fun `an answer that nobody spoke is never typed`() {
        liveRejects = true
        for (said in listOf("No speech.", "NO_SPEECH", "[no speech detected]", "<noise>", NotSpeech.MARK, "There is no clear speech in this audio.")) {
            log.clear()
            restBody = answer(said)
            val s = session()
            s.start()
            waitFor("sound") { it == "loud" }
            Thread.sleep(100)
            s.stop()
            waitFor("nothing after $said") { it == "nothing" }
            assertTrue("$said: $log", log.none { it.startsWith("final") || it.startsWith("error") })
        }
    }

    @Test fun `saying no speech out loud is typed`() {
        liveRejects = true
        cleaned = "No speech."
        restBody = answer("No speech.")
        // Half a second of quiet, then talking.
        var reads = 0
        val s = DictationSession(ctx, listener, "", "") {
            object : AudioSource {
                override fun read(buffer: ByteArray): Int {
                    Thread.sleep(5)
                    val loud = if (reads++ < 8) 4 else 8000
                    for (i in buffer.indices) buffer[i] = (if (i % 2 == 0) loud else loud shr 8).toByte()
                    return buffer.size
                }
                override fun release() {}
            }
        }
        s.start()
        waitFor("sound") { it == "loud" }
        Thread.sleep(300)
        s.stop()
        waitFor("final") { it == "final No speech. / No speech." }
    }

    @Test fun `silence is explained`() {
        val s = session(amplitude = 0)
        s.start()
        waitFor("listening") { it == "listening" }
        Thread.sleep(50)
        s.stop()
        waitFor("error") { it.startsWith("error Your phone sent only silence") }
    }

    private fun withStartSound() {
        val audio = ctx.getSystemService(android.media.AudioManager::class.java)
        audio.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
        audio.setStreamVolume(android.media.AudioManager.STREAM_SYSTEM, 5, 0)
        prefs.edit().putString(DictationPrefs.KEY_START_SOUND, "PAIR").commit()
        assertTrue(StartTone.canPlay(ctx))
    }

    @Test fun `words said during the start sound are recorded`() {
        withStartSound()
        val s = session()
        s.start()
        // The words are back before the bars move, which they do only once the sound is over.
        waitFor("partial") { it == "partial um see" }
        assertTrue(log.toString(), "loud" !in log)
        waitFor("sound") { it == "loud" }
        Thread.sleep(100) // Long enough to count as a word.
        s.stop()
        waitFor("final") { it.startsWith("final See you Thursday") }
    }

    @Test fun `the start sound alone is not a message`() {
        withStartSound()
        liveRejects = true
        val s = session()
        s.start()
        waitFor("listening") { it == "listening" }
        Thread.sleep(60)
        s.stop()
        waitFor("nothing") { it == "nothing" }
    }

    @Test fun `nothing arrives after cancel`() {
        val s = session()
        s.start()
        waitFor("partial") { it.startsWith("partial") }
        s.cancel()
        val before = log.count { it != "loud" }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals(before, log.count { it != "loud" })
        assertTrue(released)
    }

    @Test fun `with neither a key nor a speech download it says so before anyone talks`() {
        prefs.edit().remove(AppPrefs.KEY_GEMINI_API_KEY).commit()
        assertFalse(session().start())
        assertEquals(listOf("error The speech download isn't done yet. false"), log.toList())
    }

    /**
     * A stand-in for Google that hears one word in every [chunks] pieces of sound, and can drop the line, start its
     * guess over after a pause, or finish with only part of the text. The recording always holds all the words.
     */
    private inner class Speaker(val chunks: Int, val dropAt: Set<Int> = emptySet(), val pauseAt: Set<Int> = emptySet(), val finalWords: Int? = null) : Dispatcher() {
        private val pieces = java.util.concurrent.atomic.AtomicInteger()
        val said get() = pieces.get() / chunks
        private val dropped = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
        fun words(from: Int, to: Int) = (from + 1..to).joinToString(" ") { "word$it" }
        override fun dispatch(request: RecordedRequest): MockResponse = when {
            request.path!!.startsWith("/live") -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                val connectedAt = said
                var guessFrom = said
                override fun onMessage(webSocket: WebSocket, text: String) {
                    when {
                        "\"setup\"" in text -> webSocket.send("""{"setupComplete":{}}""")
                        "activityEnd" in text -> {
                            val to = finalWords?.coerceAtMost(said) ?: said
                            webSocket.send("""{"serverContent":{"inputTranscription":{"text":"${words(connectedAt, to)}"},"generationComplete":true}}""")
                        }
                        "\"audio\"" in text -> {
                            if (pieces.incrementAndGet() % chunks != 0) return
                            val n = said
                            if (n in dropAt && dropped.add(n)) { webSocket.close(1011, "Internal error"); return }
                            if (n in pauseAt) guessFrom = n - 1
                            webSocket.send("""{"serverContent":{"interimInputTranscription":{"text":"${words(guessFrom, n)}"}}}""")
                        }
                    }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            })
            request.method == "HEAD" -> MockResponse()
            "chat/completions" in request.path!! -> MockResponse().setResponseCode(500)
            // Everything that was said is in the recording, also what never reached the live service.
            else -> MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"${words(0, said)}"}]}}]}""")
        }
    }

    /** Talks until [count] words were said, stops, and gives back the text that ends up in the box. */
    private fun talk(speaker: Speaker, count: Int): String {
        server.dispatcher = speaker
        val s = session()
        assertTrue(s.start())
        val end = System.nanoTime() + 60_000_000_000
        while (speaker.said < count && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(5, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertTrue("only ${speaker.said} words", speaker.said >= count)
        s.stop()
        waitFor("final") { it.startsWith("final ") }
        val whole = speaker.words(0, count)
        fun box() = log.toList().last { it.startsWith("final ") || it.startsWith("better ") }.substringAfter(' ').substringBefore(" / ")
        val until = System.nanoTime() + 5_000_000_000
        while (!box().contains(whole, ignoreCase = true) && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10)
        }
        return box()
    }

    private fun allWordsLand(speaker: Speaker, count: Int) {
        val box = talk(speaker, count)
        val missing = (1..count).filter { n -> !Regex("\\bword$n\\b", RegexOption.IGNORE_CASE).containsMatchIn(box) }
        assertTrue("missing $missing in: $box", missing.isEmpty())
        assertEquals("said twice in: $box", box.split(" ").size, box.lowercase().split(" ").toSet().size)
    }

    @Test fun `a long message lands whole`() = allWordsLand(Speaker(chunks = 6), 300)
    @Test fun `fast talking lands whole`() = allWordsLand(Speaker(chunks = 2), 300)
    @Test fun `talking with pauses lands whole`() = allWordsLand(Speaker(chunks = 5, pauseAt = setOf(30, 60, 95)), 120)
    @Test fun `a dropped connection lands whole`() = allWordsLand(Speaker(chunks = 6, dropAt = setOf(40)), 150)
    @Test fun `a connection that keeps dropping lands whole`() = allWordsLand(Speaker(chunks = 6, dropAt = setOf(5, 40, 90, 140, 149)), 150)
    @Test fun `a final text that stops early lands whole`() = allWordsLand(Speaker(chunks = 5, finalWords = 8), 120)

    @Test fun `words come by themselves once Google answers again`() {
        val real = Repair.waits
        Repair.waits = List(5) { 0L }
        try {
            liveRejects = true
            restBody = """{"error":{"message":"The service is currently unavailable."}}"""
            session().apply { start(); waitFor("sound") { it == "loud" }; Thread.sleep(100); stop() }
            waitFor("error") { it.startsWith("error") }
            restBody = """{"candidates":[{"content":{"parts":[{"text":"back again"}]}}]}"""
            waitFor("final") { it.endsWith("/ back again") }
        } finally { Repair.waits = real }
    }
}
