package com.kafkasl.phonewhisper

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.*
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class Model(
    val name: String,
    val archive: String,
    val sizeMb: Int,
    val quality: String,
    val recommended: Boolean = false,
    /** Of the packed download. Empty if it isn't checked. */
    val sha256: String = "",
)

val MODEL_CATALOG = listOf(
    Model("Parakeet 110M", "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8",
        104, "Fast and light · English", recommended = true,
        sha256 = "17f945007b52ccd8b7200ffc7c5652e9e8e961dfdf479cefcabd06cf5703630b"),
    Model("Whisper Turbo", "sherpa-onnx-whisper-turbo",
        538, "Slow, many languages"),
    Model("Parakeet 0.6B v3", "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
        465, "Fast multilingual · EN, ES"),
    Model("Moonshine v2 Base", "sherpa-onnx-moonshine-base-en-quantized-2026-02-27",
        111, "Earlier choice · English"),
)

sealed class DownloadState {
    data class Downloading(val progress: Float) : DownloadState()
    object Extracting : DownloadState()
    object Done : DownloadState()
    data class Error(val message: String) : DownloadState()
}

object ModelDownloader {
    /** Replaced in tests. */
    internal var baseUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"
    private val client by lazy { Net.client.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS).build() }

    fun modelDir(ctx: Context, model: Model) =
        File(ctx.filesDir, "models/${model.archive}")

    fun isInstalled(ctx: Context, model: Model) =
        modelDir(ctx, model).exists()

    /** Download and extract model. Callbacks fire on background thread. */
    fun download(ctx: Context, model: Model, onState: (DownloadState) -> Unit) {
        val url = "$baseUrl/${model.archive}.tar.bz2"
        val tmpFile = File(ctx.cacheDir, "${model.archive}.tar.bz2")
        val outDir = File(ctx.filesDir, "models")
        val partDir = File(ctx.filesDir, "models-part")

        Thread {
            var whole = false
            val end = try {
                downloadFile(url, tmpFile, onState)
                whole = true
                onState(DownloadState.Extracting)
                if (model.sha256.isNotEmpty() && sha256(tmpFile) != model.sha256) throw IOException("The download was damaged")
                // Unpacked elsewhere first, so a half-finished model is never mistaken for a working one.
                partDir.deleteRecursively()
                extractTarBz2(tmpFile, partDir)
                outDir.mkdirs()
                if (!File(partDir, model.archive).renameTo(modelDir(ctx, model))) throw IOException("Couldn't save the model")
                DownloadState.Done
            } catch (e: Exception) {
                DownloadState.Error(e.message ?: "Unknown error")
            } finally {
                // What arrived before the connection dropped is kept, and the next try goes on from there.
                if (whole) tmpFile.delete()
                partDir.deleteRecursively()
            }
            // only now, or a new try right after this could lose its file to the cleaning up above
            onState(end)
        }.start()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun delete(ctx: Context, model: Model) =
        modelDir(ctx, model).deleteRecursively()

    private fun downloadFile(
        url: String, dest: File, onState: (DownloadState) -> Unit
    ) {
        val had = dest.length()
        val request = Request.Builder().url(url).apply { if (had > 0) header("Range", "bytes=$had-") }.build()
        client.newCall(request).execute().use { save(it, had, dest, onState) }
    }

    private fun save(response: okhttp3.Response, had: Long, dest: File, onState: (DownloadState) -> Unit) {
        // Asked for more than there is, so the file was already whole, or is of no use. Unpacking tells which.
        if (response.code == 416) return
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        val body = response.body ?: throw IOException("Empty response")
        val goesOn = response.code == 206
        var downloaded = if (goesOn) had else 0L
        val total = body.contentLength().let { if (it > 0) it + downloaded else it }
        var shown = 0

        body.byteStream().use { src ->
            FileOutputStream(dest, goesOn).use { dst ->
                val buf = ByteArray(16384)
                var n: Int
                while (src.read(buf).also { n = it } != -1) {
                    dst.write(buf, 0, n)
                    downloaded += n
                    // Once for each percent, not for each of thousands of small pieces.
                    val percent = if (total > 0) (downloaded * 100 / total).toInt() else 0
                    if (percent != shown) {
                        shown = percent
                        onState(DownloadState.Downloading(percent / 100f))
                    }
                }
            }
        }
        if (total > 0 && downloaded < total) throw IOException("The connection was cut off")
    }

    /** Extract tar.bz2 to outDir. Validates paths to prevent traversal. */
    fun extractTarBz2(archive: File, outDir: File) {
        outDir.mkdirs()
        val bzIn = BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))
        TarArchiveInputStream(bzIn).use { tar ->
            generateSequence { tar.nextEntry }.forEach { entry ->
                val dest = File(outDir, entry.name)
                require(dest.canonicalPath.startsWith(outDir.canonicalPath)) {
                    "Path traversal: ${entry.name}"
                }
                if (entry.isDirectory) dest.mkdirs()
                else {
                    dest.parentFile?.mkdirs()
                    FileOutputStream(dest).use { tar.copyTo(it) }
                }
            }
        }
    }
}
