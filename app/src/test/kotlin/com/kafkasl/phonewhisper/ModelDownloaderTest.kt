package com.kafkasl.phonewhisper

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ModelDownloaderTest {

    @Test fun `extracts tar bz2 with nested files`() {
        withTempDir { tmp ->
            val archive = File(tmp, "test.tar.bz2")
            val outDir = File(tmp, "out")

            writeTarBz2(archive, mapOf(
                "mymodel/tokens.txt" to "hello\nworld",
                "mymodel/encoder.onnx" to "fake-onnx-data",
            ))

            ModelDownloader.extractTarBz2(archive, outDir)

            assertTrue(File(outDir, "mymodel").isDirectory)
            assertEquals("hello\nworld", File(outDir, "mymodel/tokens.txt").readText())
            assertEquals("fake-onnx-data", File(outDir, "mymodel/encoder.onnx").readText())
        }
    }

    @Test fun `rejects path traversal`() {
        withTempDir { tmp ->
            val archive = File(tmp, "evil.tar.bz2")
            writeTarBz2(archive, mapOf("../evil.txt" to "gotcha"))

            assertThrows(IllegalArgumentException::class.java) {
                ModelDownloader.extractTarBz2(archive, File(tmp, "out"))
            }
        }
    }

    @Test fun `catalog has expected structure`() {
        assertEquals(4, MODEL_CATALOG.size)
        assertTrue(MODEL_CATALOG.any { it.recommended })
        assertTrue(MODEL_CATALOG.all { it.archive.startsWith("sherpa-onnx-") })
        assertTrue(MODEL_CATALOG.all { it.sizeMb > 0 })
    }

    @Test fun `a download that was cut off goes on where it stopped`() {
        val ctx: android.content.Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        val model = PhoneBackup.MODEL.copy(sha256 = "")
        val packed = File(ctx.cacheDir, "source").also { writeTarBz2(it, mapOf("${model.archive}/tokens.txt" to "a b c", "${model.archive}/model.int8.onnx" to "x".repeat(500))) }.readBytes()
        val half = packed.size / 2
        val asked = mutableListOf<String?>()
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val range = request.getHeader("Range").also(asked::add)
                val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                if (from >= packed.size) return okhttp3.mockwebserver.MockResponse().setResponseCode(416)
                val body = okio.Buffer().write(packed, from, packed.size - from)
                return okhttp3.mockwebserver.MockResponse().setBody(body).setResponseCode(if (from > 0) 206 else 200)
            }
        }
        val real = ModelDownloader.baseUrl
        ModelDownloader.baseUrl = server.url("/m").toString()
        try {
            fun get(): DownloadState {
                val end = java.util.concurrent.LinkedBlockingQueue<DownloadState>()
                ModelDownloader.download(ctx, model) { if (it is DownloadState.Done || it is DownloadState.Error) end.put(it) }
                return end.poll(20, java.util.concurrent.TimeUnit.SECONDS)!!
            }
            File(ctx.cacheDir, "${model.archive}.tar.bz2").writeBytes(packed.copyOf(half))
            assertEquals(DownloadState.Done, get())
            assertEquals(listOf<String?>("bytes=$half-"), asked)
            assertEquals("a b c", File(ModelDownloader.modelDir(ctx, model), "tokens.txt").readText())
            // A broken file isn't kept, or every later try would fail on it too.
            ModelDownloader.delete(ctx, model)
            File(ctx.cacheDir, "${model.archive}.tar.bz2").writeBytes(ByteArray(packed.size + 9))
            get()
            assertFalse(File(ctx.cacheDir, "${model.archive}.tar.bz2").exists())
            // A whole file that isn't the one we know is refused, even though it could be unpacked.
            val end = java.util.concurrent.LinkedBlockingQueue<DownloadState>()
            ModelDownloader.download(ctx, model.copy(sha256 = "0")) { if (it is DownloadState.Done || it is DownloadState.Error) end.put(it) }
            assertEquals(DownloadState.Error("The download was damaged"), end.poll(20, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(ModelDownloader.isInstalled(ctx, model))
        } finally {
            ModelDownloader.baseUrl = real
            ModelDownloader.delete(ctx, model)
            server.shutdown()
        }
    }

    // -- helpers --

    private fun withTempDir(block: (File) -> Unit) {
        val tmp = Files.createTempDirectory("model-test").toFile()
        try { block(tmp) } finally { tmp.deleteRecursively() }
    }

    private fun writeTarBz2(file: File, entries: Map<String, String>) {
        TarArchiveOutputStream(BZip2CompressorOutputStream(FileOutputStream(file))).use { tar ->
            for ((name, content) in entries) {
                val bytes = content.toByteArray()
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = bytes.size.toLong() })
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
    }
}
