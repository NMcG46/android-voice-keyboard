package helium314.keyboard.latin.gif

import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Build
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import helium314.keyboard.latin.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

object GifInserter {
    private const val WHATSAPP_STICKER = "image/webp.wasticker"
    private const val MAX_CACHE_BYTES = 20L * 1024 * 1024  // 20 MB
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000L    // 24 hours
    private const val GRACE_PERIOD_MS = 5L * 60 * 1000L    // 5 minutes immunity
    private val cleanupMutex = Mutex()

    /** What [editor] takes, best first. An app that takes nothing gets it by way of the clipboard. */
    fun formats(editor: EditorInfo, kind: GifKind): List<String> {
        val accepted = EditorInfoCompat.getContentMimeTypes(editor)
        fun takes(mime: String) = accepted.any { ClipDescription.compareMimeTypes(mime, it) }
        val order = when (kind) {
            GifKind.GIF -> listOf("gif", "webp")
            GifKind.STICKER -> listOf("webp", "gif", "png")
            GifKind.MEME -> listOf("png", "webp")
            GifKind.EMOJI -> listOf("webp", "png")
        }
        return order.sortedByDescending { takes("image/$it") || it == "webp" && kind != GifKind.GIF && takes(WHATSAPP_STICKER) }
    }

    /** Hands a copy of [source] to the app. Must be called on the main thread. */
    suspend fun commit(context: Context, source: File, connection: InputConnection, editor: EditorInfo, kind: GifKind): Boolean {
        val accepted = EditorInfoCompat.getContentMimeTypes(editor)
        val asSticker = kind != GifKind.GIF && accepted.any { it.equals(WHATSAPP_STICKER, ignoreCase = true) }
        val (file, mime) = withContext(Dispatchers.IO) { prepare(context, source, asSticker) } ?: run {
            toast(context, R.string.gif_error_send)
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        runCatching { context.grantUriPermission(editor.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val label = if (kind == GifKind.STICKER) "Sticker" else "GIF"
        if (accepted.any { ClipDescription.compareMimeTypes(mime, it) }) {
            val info = InputContentInfoCompat(uri, ClipDescription(label, arrayOf(mime)), null)
            val done = runCatching {
                InputConnectionCompat.commitContent(connection, editor, info, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
            }.getOrDefault(false)
            if (done) return true
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return false
        clipboard.setPrimaryClip(android.content.ClipData.newUri(context.contentResolver, label, uri))
        toast(context, R.string.gif_copied)
        return true
    }

    private suspend fun prepare(context: Context, source: File, asSticker: Boolean): Pair<File, String>? {
        val folder = File(context.cacheDir, "gif_cache").apply { mkdirs() }
        cleanup(folder)
        val header = ByteArray(32)
        source.inputStream().use { it.read(header) }
        val mime = sniffMime(header) ?: return null
        if (asSticker && mime != "image/gif") {
            val sticker = File(folder, "sticker_${UUID.randomUUID()}.wasticker")
            if (isAnimatedWebp(header)) source.copyTo(sticker)
            else if (!normalizeToWebpSticker(source, sticker)) return null
            return sticker to WHATSAPP_STICKER
        }
        val copy = File(folder, "gif_${UUID.randomUUID()}.${mime.substringAfter('/')}")
        source.copyTo(copy)
        return copy to mime
    }

    private fun isAnimatedWebp(header: ByteArray): Boolean {
        if (header.size >= 21 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() &&
            header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte() &&
            header[12] == 'V'.code.toByte() && header[13] == 'P'.code.toByte() &&
            header[14] == '8'.code.toByte() && header[15] == 'X'.code.toByte()
        ) {
            val flags = header[20].toInt()
            return (flags and 0x02) != 0
        }
        return false
    }

    private fun normalizeToWebpSticker(inputFile: File, outputFile: File): Boolean {
        return try {
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(inputFile.absolutePath, options)
            val w = options.outWidth
            val h = options.outHeight
            if (w <= 0 || h <= 0) return false

            if (w == 512 && h == 512 && inputFile.length() <= 100 * 1024 && options.outMimeType == "image/webp") {
                inputFile.copyTo(outputFile, overwrite = true)
                return true
            }

            val maxDim = maxOf(w, h)
            var sampleSize = 1
            while (maxDim / sampleSize > 1024) {
                sampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeFile(inputFile.absolutePath, decodeOptions) ?: return false

            val currMax = maxOf(bitmap.width, bitmap.height)
            val scale = 512f / currMax
            val targetW = (bitmap.width * scale).toInt().coerceIn(1, 512)
            val targetH = (bitmap.height * scale).toInt().coerceIn(1, 512)

            val scaled = if (targetW != bitmap.width || targetH != bitmap.height) {
                Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            } else {
                bitmap
            }

            val canvasBitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(canvasBitmap)
            val left = (512 - targetW) / 2f
            val top = (512 - targetH) / 2f
            canvas.drawBitmap(scaled, left, top, null)

            val baos = ByteArrayOutputStream()
            var quality = 90
            var compressedBytes: ByteArray
            while (true) {
                baos.reset()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val format = if (quality == 90 && canvasBitmap.hasAlpha()) {
                        Bitmap.CompressFormat.WEBP_LOSSLESS
                    } else {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    }
                    canvasBitmap.compress(format, quality, baos)
                } else {
                    @Suppress("DEPRECATION")
                    canvasBitmap.compress(Bitmap.CompressFormat.WEBP, quality, baos)
                }
                compressedBytes = baos.toByteArray()
                if (compressedBytes.size <= 100 * 1024 || quality <= 30) {
                    break
                }
                quality -= 15
            }

            outputFile.writeBytes(compressedBytes)

            if (scaled != bitmap) scaled.recycle()
            bitmap.recycle()
            canvasBitmap.recycle()
            outputFile.exists() && outputFile.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    private fun sniffMime(bytes: ByteArray): String? {
        if (bytes.size >= 6 && (bytes.startsWith("GIF87a".toByteArray()) || bytes.startsWith("GIF89a".toByteArray()))) {
            return "image/gif"
        }
        if (bytes.size >= 12 && bytes.startsWith("RIFF".toByteArray()) &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()) {
            return "image/webp"
        }
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()) {
            return "image/png"
        }
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        return null
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        for (i in prefix.indices) {
            if (this[i] != prefix[i]) return false
        }
        return true
    }

    private suspend fun cleanup(dir: File) = cleanupMutex.withLock {
        val now = System.currentTimeMillis()
        val files = dir.listFiles() ?: return@withLock

        val eligible = files.filter { file ->
            val modified = file.lastModified()
            if (modified > now) {
                file.setLastModified(now)
            }
            // Protect files created in the last 5 minutes from eviction
            (now - modified) > GRACE_PERIOD_MS
        }.sortedBy { it.lastModified() }

        var total = files.sumOf { it.length() }
        for (f in eligible) {
            if (now - f.lastModified() > MAX_AGE_MS || total > MAX_CACHE_BYTES) {
                val len = f.length()
                if (f.delete()) {
                    total -= len
                }
            }
        }
    }

    fun toast(context: Context, @StringRes text: Int) = Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
}
