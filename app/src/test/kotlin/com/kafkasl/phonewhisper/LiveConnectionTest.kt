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
                "audioStreamEnd" in text -> ws.send(
                    """{"serverContent":{"inputTranscription":{"text":"See you Thursday."},"generationComplete":true}}""")
                "audio/pcm" in text -> ws.send("""{"serverContent":{"interimInputTranscription":{"text":"See you"}}}""")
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
}
