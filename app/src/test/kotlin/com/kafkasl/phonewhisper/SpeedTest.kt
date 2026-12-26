package com.kafkasl.phonewhisper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** Guards the things that keep the app fast and light. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeedTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private fun file(name: String) = File(javaClass.getResource("/patch/$name.bin")!!.toURI())

    @Test fun `a patch turns the old file into the new one`() {
        val made = File(ctx.cacheDir, "made")
        Patch.apply(file("old"), file("patch"), made)
        assertArrayEquals(file("new").readBytes(), made.readBytes())
    }

    @Test fun `a damaged patch is refused`() {
        val bad = File(ctx.cacheDir, "bad").apply { writeBytes(file("patch").readBytes().copyOf(120)) }
        assertTrue(runCatching { Patch.apply(file("old"), bad, File(ctx.cacheDir, "made")) }.isFailure)
    }

    @Test fun `only the fast cores count`() {
        assertEquals(4, Cores.fastOf(listOf(326, 326, 326, 792, 792, 792, 792, 1024))) // like the Galaxy S23+
        assertEquals(2, Cores.fastOf(listOf(414, 414, 414, 414, 414, 414, 1024, 1024))) // two fast, six slow
        assertEquals(4, Cores.fastOf(List(8) { 1024 }))
        assertEquals(2, Cores.fastOf(listOf(1024, 200, 200, 200)))
        assertEquals(4, Cores.fastOf(emptyList()))
    }

    @Test fun `the sound arrives whole and in order, in few messages`() {
        val got = CopyOnWriteArrayList<String>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {
                override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                    got += text
                    if ("setup" in text) webSocket.send("""{"setupComplete":{}}""")
                    if ("activityEnd" in text) webSocket.send("""{"serverContent":{"inputTranscription":{"text":"hi"},"generationComplete":true}}""")
                }
            }))
            val was = GeminiLiveClient.wsEndpoint
            GeminiLiveClient.wsEndpoint = server.url("/ws").toString().replace("http", "ws")
            try {
                val sound = ByteArray(1024 * 33 + 300) { (it * 7 + it / 251).toByte() }
                val session = GeminiLiveClient.startStream("k", "m", null, object : StreamListener {
                    override fun onReady() {}
                    override fun onTranscriptUpdate(committed: String, interim: String) {}
                    override fun onFinalized(fullText: String) {}
                    override fun onError(message: String, partialCommitted: String) {}
                })
                for (from in sound.indices step 1024) sound.copyOfRange(from, minOf(from + 1024, sound.size)).let { session.sendPcm(it, it.size) }
                session.finish()
                val end = System.nanoTime() + 5_000_000_000
                while (got.none { "activityEnd" in it }) { check(System.nanoTime() < end); Thread.sleep(5) }
                val pieces = got.filter { "\"audio\"" in it }.map {
                    Base64.getDecoder().decode(JSONObject(it).getJSONObject("realtimeInput").getJSONObject("audio").getString("data"))
                }
                assertArrayEquals(sound, pieces.fold(ByteArray(0)) { a, b -> a + b })
                assertEquals(17, pieces.size)
                assertTrue("activityEnd" in got.last())
            } finally {
                GeminiLiveClient.wsEndpoint = was
            }
        }
    }

    @Test fun `an unchanged update file isn't sent again`() {
        val asked = CopyOnWriteArrayList<String?>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    asked += request.getHeader("If-None-Match")
                    return if (asked.last() == "\"a\"") MockResponse().setResponseCode(304)
                    else MockResponse().setHeader("ETag", "\"a\"").setBody("""{"versionCode":${BuildConfig.VERSION_CODE},"apkUrl":"https://x.invalid/a","sha256":"x"}""")
                }
            }
            Updater.updateUrl = server.url("/latest.json").toString()
            Updater.freshUrl = null
            repeat(2) {
                Updater.set(ctx, Updater.State(Updater.Stage.IDLE))
                Updater.check(ctx)
                val end = System.nanoTime() + 5_000_000_000
                while (Updater.state.stage != Updater.Stage.CURRENT) { check(System.nanoTime() < end) { Updater.state }; Thread.sleep(5) }
                Thread.sleep(50)
            }
            assertEquals(listOf(null, "\"a\""), asked.toList())
            assertTrue(Updater.untilDue(ctx) > 0)
            assertFalse(Updater.hasUpdate(ctx))
        }
    }

    @Test fun `spoken text is cleaned the same way every time`() {
        val said = "um so meet at 2 actually 3 open paren maybe close paren question mark"
        assertEquals(Cleanup.offline(said, emptyList()), Cleanup.offline(said, emptyList()))
        assertEquals(listOf("a", "b", "c"), Heard.wordsOf("  a b\n\tc "))
        assertEquals(emptyList<String>(), Heard.wordsOf(" "))
    }
}
