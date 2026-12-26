package com.kafkasl.phonewhisper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The real speech model on real voices. Skipped unless REAL_SPEECH names a folder with *.pcm recordings (16 kHz, 16 bit,
 * mono) next to *.txt files of what was said, REAL_MODEL the unpacked speech model, and /usr/java/packages/lib
 * holds the desktop version of sherpa-onnx.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealSpeechTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After fun tearDown() { File(ctx.filesDir, "models/${PhoneBackup.MODEL.archive}").delete() }

    @Test fun `live words from real voices are right and end in the whole text`() {
        val clips = System.getenv("REAL_SPEECH")
        assumeTrue(clips != null)
        File(ctx.filesDir, "models").mkdirs()
        java.nio.file.Files.createSymbolicLink(File(ctx.filesDir, "models/${PhoneBackup.MODEL.archive}").toPath(), File(System.getenv("REAL_MODEL")!!).toPath())
        for (clip in File(clips!!).listFiles()!!.filter { it.extension == "pcm" }.sorted()) {
            val done = CountDownLatch(1)
            val live = mutableListOf<Pair<Double, String>>()
            var text = ""
            val pcm = clip.readBytes()
            var sent = 0
            val session = PhoneBackup.listen(ctx, "en-US", object : StreamListener {
                override fun onTranscriptUpdate(committed: String, interim: String) { live += sent / 32000.0 to "$committed $interim" }
                override fun onFinalized(fullText: String) { text = fullText; done.countDown() }
                override fun onError(message: String, partialCommitted: String) { text = "ERROR $message"; done.countDown() }
            })!!
            // At twice the speed of real talking.
            val began = System.nanoTime()
            while (sent < pcm.size) {
                val n = minOf(1024, pcm.size - sent)
                session.sendPcm(pcm.copyOfRange(sent, sent + n)); sent += n
                val ahead = sent / 64 - (System.nanoTime() - began) / 1_000_000
                if (ahead > 0) Thread.sleep(ahead)
            }
            val stopped = System.nanoTime()
            session.finish()
            assertTrue(done.await(60, TimeUnit.SECONDS))
            assertTrue(text, !text.startsWith("ERROR"))
            val wait = (System.nanoTime() - stopped) / 1_000_000
            val said = plain(File(clip.path.removeSuffix("pcm") + "txt").readText())
            val wrong = 100.0 * distance(said, plain(text)) / said.size
            println("${clip.name}: ${pcm.size / 32000} s, first words at ${"%.1f".format(live.first().first)} s, ${live.size} updates, " +
                "$wait ms after stop, ${"%.1f".format(wrong)}% wrong\n  ${Cleanup.offline(text, emptyList(), punctuate = true).take(400)}")
            assertTrue("$wrong% wrong: $text", wrong < 15)
            live.zipWithNext { a, b -> assertTrue("shrank: ${a.second} -> ${b.second}", Heard.wordsOf(b.second).size >= Heard.wordsOf(a.second).size - 3) }
        }
    }

    private fun plain(t: String) = t.lowercase().replace("mr.", "mister").replace(Regex("[^a-z' ]"), " ").split(" ").filter { it.isNotEmpty() }

    private fun distance(a: List<String>, b: List<String>): Int {
        var row = IntArray(b.size + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.size + 1); next[0] = i + 1
            for (j in b.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            row = next
        }
        return row.last()
    }
}
