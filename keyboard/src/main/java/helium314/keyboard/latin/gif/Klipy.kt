// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.gif

import android.content.Context
import android.net.Uri
import helium314.keyboard.latin.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** What can be searched, and what KLIPY calls it. */
enum class GifKind(val path: String, val formats: String) {
    // asking for a format that a kind doesn't have gives nothing at all
    GIF("gifs", "gif,webp"), STICKER("stickers", "gif,webp,png"), MEME("static-memes", "webp,png"), EMOJI("emojis", "webp,png")
}

/** One size of a picture in one format. */
data class GifFile(val url: String, val format: String, val width: Int, val height: Int, val bytes: Long)

/** [files] go from large to small, as KLIPY lists them. */
data class Gif(val id: String, val kind: GifKind, val title: String, val files: List<GifFile>) {
    val width get() = files.first().width.coerceAtLeast(1)
    val height get() = files.first().height.coerceAtLeast(1)

    /** Small enough to load many at once, large enough to be sharp in the panel. */
    val preview: GifFile
        get() = files.lastOrNull { it.format == "webp" && maxOf(it.width, it.height) >= PREVIEW_PIXELS } ?: files.first()

    /** The best one that can be sent. [formats] is in the order the app at the other end likes them. */
    fun toSend(formats: List<String>): GifFile? = formats.firstNotNullOfOrNull { format ->
        val sizes = files.filter { it.format == format }
        sizes.firstOrNull { it.bytes <= GOOD_BYTES } ?: sizes.minByOrNull { it.bytes }
    }

    fun toJson() = JSONObject().put("id", id).put("kind", kind.name).put("title", title)
        .put("files", JSONArray(files.map {
            JSONObject().put("url", it.url).put("format", it.format).put("width", it.width).put("height", it.height).put("size", it.bytes)
        }))

    companion object {
        private const val PREVIEW_PIXELS = 160
        private const val GOOD_BYTES = 2_500_000L

        fun fromJson(json: JSONObject) = runCatching {
            val files = json.getJSONArray("files")
            Gif(json.getString("id"), GifKind.valueOf(json.getString("kind")), json.getString("title"),
                (0 until files.length()).map { file(files.getJSONObject(it), files.getJSONObject(it).getString("format")) })
        }.getOrNull()?.takeIf { it.files.isNotEmpty() }

        internal fun file(json: JSONObject, format: String) =
            GifFile(json.getString("url"), format, json.optInt("width"), json.optInt("height"), json.optLong("size"))
    }
}

class GifPage(val gifs: List<Gif>, val hasNext: Boolean)

class GifException(val busy: Boolean) : IOException()

/**
 * Finds GIFs, stickers and memes at KLIPY. Only the words typed into the GIF search are sent.
 * The free key allows few searches an hour, so every answer is kept on the phone for a while.
 */
object Klipy {
    private const val API = "https://api.klipy.com/api/v1/"
    private const val MEDIA_HOST = "static.klipy.com"
    private const val PAGE_SIZE = 24
    private const val HOUR = 60 * 60 * 1000L
    private const val MAX_FILE_BYTES = 15L * 1024 * 1024
    private const val MAX_CACHE_BYTES = 40L * 1024 * 1024
    private val SIZES = listOf("hd", "md", "sm", "xs")
    private val downloads = Dispatchers.IO.limitedParallelism(6)
    private val cleaning = Mutex()

    /** Without a key, for example in a build of someone else, there is no GIF button. */
    val isAvailable get() = BuildConfig.KLIPY_KEY.isNotEmpty()

    /** An empty [query] gives what is popular now. Pages count from 1. */
    suspend fun load(context: Context, kind: GifKind, query: String, page: Int): GifPage = withContext(downloads) {
        val words = query.trim().lowercase()
        val path = "${kind.path}/${if (words.isEmpty()) "trending?" else "search?q=${Uri.encode(words)}&"}" +
            "per_page=$PAGE_SIZE&page=$page&locale=${Locale.getDefault().country.lowercase()}&format_filter=${kind.formats}"
        val saved = File(folder(context, "lists"), name(path))
        val keep = if (words.isEmpty()) 6 * HOUR else 24 * HOUR
        if (System.currentTimeMillis() - saved.lastModified() < keep)
            runCatching { parse(kind, saved.readText()) }.getOrNull()?.takeIf { it.gifs.isNotEmpty() }?.let { return@withContext it }
        try {
            download("$API${BuildConfig.KLIPY_KEY}/$path", saved)
            parse(kind, saved.readText())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // rather something older than nothing
            runCatching { parse(kind, saved.readText()) }.getOrNull() ?: throw e
        }
    }

    /** The picture itself, from the phone if it was shown before. */
    suspend fun file(context: Context, file: GifFile): File = withContext(downloads) {
        val url = Uri.parse(file.url)
        if (url.scheme != "https" || url.host != MEDIA_HOST) throw GifException(false)
        val saved = File(folder(context, "files"), name(file.url))
        if (saved.exists()) saved.setLastModified(System.currentTimeMillis())
        else download(file.url, saved)
        saved
    }

    /** Throws away what was not looked at for the longest time. */
    suspend fun clean(context: Context) = withContext(Dispatchers.IO) {
        cleaning.withLock {
            val files = listOf("lists", "files").flatMap { folder(context, it).listFiles()?.toList().orEmpty() }.sortedByDescending { it.lastModified() }
            var total = 0L
            for (file in files) {
                total += file.length()
                if (total > MAX_CACHE_BYTES || System.currentTimeMillis() - file.lastModified() > 7 * 24 * HOUR) file.delete()
            }
        }
    }

    internal fun parse(kind: GifKind, answer: String): GifPage {
        val data = JSONObject(answer).getJSONObject("data")
        val items = data.getJSONArray("data")
        val gifs = (0 until items.length()).mapNotNull { index ->
            val item = items.getJSONObject(index)
            val bySize = item.optJSONObject("file") ?: return@mapNotNull null
            val files = SIZES.mapNotNull { bySize.optJSONObject(it) }.flatMap { formats ->
                formats.keys().asSequence().toList().mapNotNull { format -> formats.optJSONObject(format)?.let { Gif.file(it, format) } }
            }
            if (files.isEmpty()) null else Gif(item.optString("id"), kind, item.optString("title"), files)
        }
        return GifPage(gifs, data.optBoolean("has_next"))
    }

    private suspend fun download(url: String, target: File) {
        val part = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.part")
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw GifException(busy = code == 429)
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        kotlin.coroutines.coroutineContext.ensureActive() // scrolled away
                        total += count
                        if (total > MAX_FILE_BYTES) throw GifException(false)
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (!part.renameTo(target)) throw IOException()
        } finally {
            part.delete()
            connection.disconnect()
        }
    }

    private fun folder(context: Context, name: String) = File(context.cacheDir, "klipy/$name").apply { mkdirs() }

    private fun name(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
}
