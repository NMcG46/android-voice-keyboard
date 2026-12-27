package com.kafkasl.phonewhisper

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.translate.Translate
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranslatorTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    private val server = MockWebServer()
    private var answer: Translate.Answer? = null

    @Before fun setUp() {
        prefs.edit().putString(AppPrefs.KEY_GEMINI_API_KEY, "test").putString(DictationPrefs.KEY_WORDS, "Smith & Sons")
            .putString(AppPrefs.KEY_CLEANUP_BASE_URL, server.url("/v1").toString()).commit()
    }

    @After fun tearDown() = server.shutdown()

    private fun ask(text: String): Runnable = Translator.translate(ctx, text, "Spanish") { answer = it }

    private fun waitForAnswer(ms: Long = 5000): Translate.Answer? {
        val end = System.nanoTime() + ms * 1_000_000
        while (answer == null && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return answer
    }

    @Test fun `a message comes back translated, and names stay`() {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Nos vemos a las seis"}}]}"""))
        ask("See you at six")
        assertEquals("Nos vemos a las seis", (waitForAnswer() as Translate.Answer.Done).text)
        val sent = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        val prompt = sent.getJSONObject(0).getString("content")
        assertTrue(prompt, "Spanish" in prompt && "Smith & Sons" in prompt)
        assertTrue("See you at six" in sent.getJSONObject(1).getString("content"))
    }

    @Test fun `without a key it leads to the setup and sends nothing`() {
        prefs.edit().remove(AppPrefs.KEY_GEMINI_API_KEY).commit()
        ask("See you at six")
        assertNotNull((waitForAnswer() as Translate.Answer.Failed).fix)
        assertEquals(0, server.requestCount)
    }

    @Test fun `a full limit is explained`() {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Quota exceeded"}}"""))
        ask("See you at six")
        val failed = waitForAnswer() as Translate.Answer.Failed
        assertTrue(failed.message, "limit" in failed.message)
        assertNull(failed.fix)
    }

    @Test fun `nothing arrives after it was closed`() {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Nos vemos"}}]}"""))
        ask("See you").run()
        assertNull(waitForAnswer(400))
    }
}
