package com.kafkasl.phonewhisper

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Runs the real client against a stand-in for Google's speech service. */
class LiveConnectionTest {
    private val server = MockWebServer()
    private val realEndpoint = GeminiLiveClient.wsEndpoint

    private fun serve(onMessage: (WebSocket, String) -> Unit) {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) = onMessage(webSocket, text)
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        }))
        GeminiLiveClient.wsEndpoint = server.url("/live").toString()
    }

    @After fun tearDown() {
        GeminiLiveClient.wsEndpoint = realEndpoint
        server.shutdown()
    }

    @Test fun `a rejected key is reported at once`() {
        serve { ws, _ -> ws.close(1007, "API key not valid. Please pass a valid API key.") }
        val problem = SelfCheck.checkLive("k", "m", timeoutSec = 5)
        assertEquals("API key not valid. Please pass a valid API key.", problem)
        assertEquals(Problem.Fix.KEY, Problem.explain(problem).fix)
    }

    @Test fun `a refused connection is reported`() {
        server.enqueue(MockResponse().setResponseCode(403))
        GeminiLiveClient.wsEndpoint = server.url("/live").toString()
        assertTrue(SelfCheck.checkLive("k", "m", timeoutSec = 5)!!.startsWith("HTTP 403"))
    }

    @Test fun `a working service passes the check`() {
        serve { ws, _ -> ws.send("""{"setupComplete":{}}""") }
        assertNull(SelfCheck.checkLive("k", "m", timeoutSec = 5))
    }

    @Test fun `speech comes back as text`() {
        serve { ws, text ->
            when {
                "\"setup\"" in text -> ws.send("""{"setupComplete":{}}""")
                "activityEnd" in text -> ws.send(
                    """{"serverContent":{"inputTranscription":{"text":"See you Thursday."},"generationComplete":true}}""")
                "\"audio\"" in text -> ws.send("""{"serverContent":{"interimInputTranscription":{"text":"See you"}}}""")
            }
        }
        val result = CompletableFuture<String>()
        val session = GeminiLiveClient.startStream("k", "m", null, object : StreamListener {
            override fun onTranscriptUpdate(committed: String, interim: String) {}
            override fun onFinalized(fullText: String) { result.complete(fullText) }
            override fun onError(message: String, partialCommitted: String) { result.complete("error: $message") }
        })
        session.sendPcm(ByteArray(3200), 3200)
        session.finish()
        assertEquals("See you Thursday.", result.get(5, TimeUnit.SECONDS))
    }

    private fun dictate(vararg afterStop: String): Pair<String, Long> {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        serve { ws, text ->
            seen += text
            when {
                "\"setup\"" in text -> ws.send("""{"setupComplete":{}}""")
                "activityEnd" in text -> afterStop.forEach { ws.send("""{"serverContent":$it}""") }
                "\"audio\"" in text -> ws.send("""{"serverContent":{"interimInputTranscription":{"text":"front left this is the message"}}}""")
            }
        }
        val heard = CompletableFuture<Unit>()
        val result = CompletableFuture<String>()
        val session = GeminiLiveClient.startStream("k", "m", null, object : StreamListener {
            override fun onTranscriptUpdate(committed: String, interim: String) { heard.complete(Unit) }
            override fun onFinalized(fullText: String) { result.complete(fullText) }
            override fun onError(message: String, partialCommitted: String) { result.complete("error: $message") }
        }, listOf("Acme"))
        session.sendPcm(ByteArray(3200), 3200)
        heard.get(5, TimeUnit.SECONDS)
        val stopped = System.nanoTime()
        session.finish()
        val text = result.get(5, TimeUnit.SECONDS)
        assertTrue("Acme" in seen[0] && "\"disabled\":true" in seen[0])
        assertTrue("activityStart" in seen[1])
        return text to (System.nanoTime() - stopped) / 1_000_000
    }

    @Test fun `finished text doesn't wait for a done message that never comes`() {
        val (text, ms) = dictate("""{"inputTranscription":{"text":"Front left, this is the message."}}""")
        assertEquals("Front left, this is the message.", text)
        assertTrue("$ms ms", ms < 1500)
    }

    @Test fun `finished text that stops at a pause is completed from the live words`() {
        val (text, _) = dictate("""{"inputTranscription":{"text":"Front left"},"generationComplete":true}""")
        assertEquals("Front left this is the message", text)
    }

    private val long = (1..90).joinToString(" ") { "word$it" }

    private fun dictateLong(live: List<String>, afterStop: List<Pair<Long, String>>, drop: Boolean = false): String {
        val audio = java.util.concurrent.atomic.AtomicInteger()
        serve { ws, text ->
            when {
                "\"setup\"" in text -> ws.send("""{"setupComplete":{}}""")
                "activityEnd" in text -> Thread {
                    for ((wait, message) in afterStop) { Thread.sleep(wait); ws.send("""{"serverContent":$message}""") }
                    if (drop) ws.cancel()
                }.start()
                "\"audio\"" in text -> live.getOrNull(audio.getAndIncrement())
                    ?.let { ws.send("""{"serverContent":{"interimInputTranscription":{"text":"$it"}}}""") }
            }
        }
        val seen = java.util.concurrent.atomic.AtomicInteger()
        val result = CompletableFuture<String>()
        val session = GeminiLiveClient.startStream("k", "m", null, object : StreamListener {
            override fun onTranscriptUpdate(committed: String, interim: String) { seen.incrementAndGet() }
            override fun onFinalized(fullText: String) { result.complete(fullText) }
            override fun onError(message: String, partialCommitted: String) { result.complete(partialCommitted) }
        })
        // As much sound as goes into one message to Google, so the server answers each of them.
        repeat(live.size) { session.sendPcm(ByteArray(2048), 2048) }
        while (seen.get() < live.size) Thread.sleep(5)
        session.finish()
        return result.get(8, TimeUnit.SECONDS)
    }

    private fun final(text: String) = """{"inputTranscription":{"text":"$text"}}"""
    private fun count(text: String) = text.split(" ").size

    @Test fun `a long message survives a first piece that is worded differently`() {
        // What 1.14 lost: only the first piece came in time, and one word in it had changed.
        val text = dictateLong(listOf(long), listOf(100L to final("Word1 were2 word3 word4 word5.")))
        assertEquals(90, count(text))
        assertTrue(text.endsWith("word90"))
    }

    @Test fun `a long message that arrives in slow pieces is whole and not doubled`() {
        val pieces = long.split(" ").chunked(30).map { 600L to final(it.joinToString(" ")) }
        assertEquals(long, dictateLong(listOf(long), pieces))
    }

    @Test fun `a long message survives a dropped connection and silence from Google`() {
        assertEquals(long, dictateLong(listOf(long), listOf(50L to "{}"), drop = true))
        assertEquals(long, dictateLong(listOf(long), emptyList()))
    }

    @Test fun `a guess that starts over keeps the words before it`() {
        val text = dictateLong(listOf(long, "and one more thing"), emptyList())
        assertTrue(text, text.startsWith("word1 ") && "word90" in text && text.endsWith("and one more thing"))
    }

    @Test fun `a refused setup makes the next dictation use the plain one`() {
        try {
            serve { ws, _ -> ws.close(1007, "Unknown name \"customVocabulary\"") }
            SelfCheck.checkLive("k", "m", timeoutSec = 5)
            assertTrue(GeminiLiveClient.plainSetup)
        } finally {
            GeminiLiveClient.plainSetup = false
        }
    }

    @Test fun `repeated words in the running guess are dropped`() {
        assertEquals("see you soon", GeminiLiveClient.newWords("", "see you soon"))
        assertEquals("see you soon", GeminiLiveClient.newWords("Hi Sam.", "hi Sam see you soon"))
        assertEquals("maybe later", GeminiLiveClient.newWords("I can come by today.", "by today maybe later"))
        assertEquals("today works", GeminiLiveClient.newWords("I can come by today.", "today works"))
    }
}
