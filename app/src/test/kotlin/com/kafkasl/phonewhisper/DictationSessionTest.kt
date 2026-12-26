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
        override fun onWorking() { log += "working" }
        override fun onFinal(text: String, raw: String) { log += "final $text / $raw" }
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

    @Test fun `speech becomes cleaned text`() {
        val s = session()
        assertTrue(s.start())
        waitFor("partial") { it == "partial um see" }
        s.stop()
        waitFor("final") { it == "final See you Thursday. / um see you Thursday" }
        assertTrue(log.containsAll(listOf("listening", "loud", "working", "partial See you Thursday")))
        assertTrue(Diag.recent(ctx), Regex("After stop: words \\d+, cleanup by Google \\d+, total \\d+").containsMatchIn(Diag.recent(ctx)))
        assertTrue(released)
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

    @Test fun `silence is explained`() {
        val s = session(amplitude = 0)
        s.start()
        waitFor("listening") { it == "listening" }
        Thread.sleep(50)
        s.stop()
        waitFor("error") { it.startsWith("error Your phone sent only silence") }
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

    @Test fun `a missing key is refused up front`() {
        prefs.edit().remove(AppPrefs.KEY_GEMINI_API_KEY).commit()
        assertFalse(session().start())
        assertEquals(listOf("error Your speech key isn't saved yet false"), log.toList())
    }
}
