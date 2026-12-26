package com.kafkasl.phonewhisper

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import helium314.keyboard.latin.sound.KeyClick
import helium314.keyboard.latin.suggestions.Conversation
import helium314.keyboard.latin.utils.FrameMeter
import helium314.keyboard.latin.utils.WordBoxes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/** Turns raw service errors into a sentence that says what to do. */
object Problem {
    internal const val SPEECH_NOT_READY = "on-phone model missing"
    enum class Fix { NONE, KEY, MICROPHONE, BACKUP }
    /** [short] is a few words, for a hint while talking. */
    data class Explained(val text: String, val fix: Fix = Fix.NONE, val short: String = "Not sent")

    fun isLimit(raw: String?): Boolean {
        val m = raw.orEmpty().lowercase()
        return listOf("quota", "resource_exhausted", "resource exhausted", "rate limit", "429").any { it in m }
    }

    fun isOffline(raw: String?): Boolean {
        val m = raw.orEmpty().lowercase()
        return listOf("unable to resolve host", "failed to connect", "timeout", "timed out", "network", "connection reset",
            "software caused connection abort", "unreachable").any { it in m }
    }

    fun explain(raw: String?): Explained {
        val m = raw.orEmpty().lowercase()
        fun has(vararg parts: String) = parts.any { it in m }
        return when {
            raw == SPEECH_NOT_READY -> Explained("Your words are saved. They appear when the speech download is done.", Fix.BACKUP, "Words are saved")
            has("no speech heard") -> Explained("I didn't hear any words. Try again a little closer.")
            has("leaked") ->
                Explained("Google blocked your key because it was exposed. Make a new one and paste it in.", Fix.KEY)
            has("api key missing") -> Explained("Your Google key isn't saved yet.", Fix.KEY, "No key yet")
            has("api key", "api_key", "unauthenticated", "permission denied", "permission_denied", "401", "403") ->
                Explained("Google didn't accept your key. Paste a new one.", Fix.KEY, "Key problem")
            isLimit(raw) ->
                Explained("You've reached Google's free limit for now.", Fix.BACKUP, "Limit reached")
            has("location is not supported") -> Explained("Google doesn't offer this service where you are.")
            isOffline(raw) ->
                Explained("Can't reach Google. Check your internet connection.", Fix.BACKUP, "Offline")
            has("not found", "not supported") -> Explained("Google changed its speech service. Send a report so it can be fixed.")
            has("overloaded", "unavailable", "internal error", "http 5") ->
                Explained("Google's speech service is having trouble. Try again in a minute.", Fix.BACKUP)
            m.isBlank() -> Explained("Something went wrong and Google didn't say why.")
            else -> Explained("Google's speech service said: ${Diag.redact(raw.orEmpty()).take(140)}")
        }
    }
}

/**
 * A short log of what happened, kept on the phone. It holds event names, sizes and error messages,
 * and never the words spoken or any key.
 */
object Diag {
    private const val MAX_LINES = 60
    private const val FILE = "diagnostics.txt"
    private val lines = ArrayDeque<String>()
    private var loaded = false
    private var saving = false
    private val writer = Executors.newSingleThreadScheduledExecutor { Thread(it, "diagnostics").apply { isDaemon = true } }
    private val keyLike = Regex("(AIza[\\w-]{10,}|AQ\\.[\\w-]{10,}|sk_[\\w-]{10,}|(?<=key=)[^&\\s]+)")

    fun redact(text: String): String = keyLike.replace(text, "[key removed]")

    @Synchronized
    fun log(ctx: Context, event: String) {
        load(ctx)
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        lines.addLast("$stamp ${redact(event).replace('\n', ' ').take(240)}")
        while (lines.size > MAX_LINES) lines.removeFirst()
        save(ctx.applicationContext ?: ctx)
    }

    /** Writes a moment later on its own thread, so several events cost one write and never hold up the screen. */
    private fun save(ctx: Context) {
        if (saving) return
        saving = true
        writer.schedule({
            val text = synchronized(this) { saving = false; lines.joinToString("\n") }
            try { ctx.filesDir.resolve(FILE).writeText(text) } catch (_: Exception) {}
        }, 300, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    fun recent(ctx: Context): String {
        load(ctx)
        return lines.joinToString("\n").ifEmpty { "Nothing logged yet" }
    }

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try { ctx.filesDir.resolve(FILE).takeIf { it.exists() }?.readLines()?.let(lines::addAll) } catch (_: Exception) {}
    }

    fun report(ctx: Context, checks: List<SelfCheck.Line> = emptyList(), withApps: Boolean = true): String = buildString {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        appendLine("Hold to Talk ${BuildConfig.VERSION_NAME} report")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        appendLine("Microphone allowed: ${yes(SelfCheck.micAllowed(ctx))}")
        appendLine("Bubble on: ${yes(WhisperAccessibilityService.instance != null)}")
        appendLine("Google key saved: ${yes(AppPrefs.geminiApiKey(prefs).isNotBlank())}")
        appendLine("Setup finished: ${yes(SetupActivity.isDone(ctx))}")
        appendLine("On-phone mode: ${yes(AppPrefs.isOnPhone(prefs))}, speech model: ${yes(PhoneBackup.isReady(ctx))}")
        if (!AppPrefs.isElevenLabs(prefs)) appendLine("Speech model: ${AppPrefs.streamingModel(prefs)}")
        for (c in checks) appendLine("${if (c.ok) "OK" else "PROBLEM"}: ${c.text}${c.detail?.let { " [${redact(it)}]" } ?: ""}")
        appendLine("Keyboard: screen at ${FrameMeter.screen.ifEmpty { "?" }}, ${FrameMeter.keyboard.summary()}")
        appendLine("Words from the screen: ${Conversation.summary()}")
        WordBoxes.summary(withApps).forEach(::appendLine)
        appendLine("Key sounds: ${KeyClick.summary(ctx)}")
        appendLine("Recent events:")
        append(recent(ctx))
    }

    fun copyReport(ctx: Context, checks: List<SelfCheck.Line> = emptyList()) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Hold to Talk report", report(ctx, checks)))
    }

    /** The same report for a public place: also without the names of the apps the person writes in. */
    fun publicReport(ctx: Context): String {
        val all = report(ctx, withApps = false).lines()
        val events = all.indexOfFirst { it == "Recent events:" } + 1
        return (all.take(events) + all.drop(events).takeLast(PUBLIC_LINES).map { APP.replace(it, "start in an app") }).joinToString("\n")
    }

    private const val PUBLIC_LINES = 30
    private val APP = Regex("start in [\\w.]+")

    private fun yes(b: Boolean) = if (b) "yes" else "no"
}

/** Tries each part dictation needs and says which one is broken. */
object SelfCheck {
    data class Line(val ok: Boolean, val text: String, val detail: String? = null)

    fun micAllowed(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Runs off the main thread and calls [done] there too. */
    fun run(ctx: Context, done: (List<Line>) -> Unit) = thread(name = "self-check") {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        val lines = mutableListOf<Line>()
        lines += if (WhisperAccessibilityService.instance != null) Line(true, "The bubble is on")
        else Line(false, "The bubble is off. Open the setup guide to turn it on.")
        lines += checkMic(ctx)
        val key = AppPrefs.geminiApiKey(prefs)
        when {
            AppPrefs.isOnPhone(prefs) -> lines +=
                if (LocalTranscriber.availableModels(ctx).isNotEmpty()) Line(true, "On-phone speech model is installed")
                else Line(false, if (PhoneBackup.downloading) "The speech download isn't done yet. ${PhoneBackup.status}" else "The speech download is missing. Tap the status at the top of the app to get it.")
            AppPrefs.isElevenLabs(prefs) -> lines += Line(true, "Using ElevenLabs (not checked)")
            else -> {
                val problem = checkLive(key, AppPrefs.streamingModel(prefs))
                lines += if (problem == null) Line(true, "Google's speech service is ready")
                else Line(false, Problem.explain(problem).text, problem)
            }
        }
        for (l in lines) Diag.log(ctx, "check ${if (l.ok) "ok" else "problem"}: ${l.text} ${l.detail.orEmpty()}")
        done(lines)
    }

    private fun checkMic(ctx: Context): Line {
        if (!micAllowed(ctx)) return Line(false, "The microphone isn't allowed. Open the setup guide to allow it.")
        val rec = try {
            val size = maxOf(AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 6400)
            @Suppress("MissingPermission")
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, size)
        } catch (e: Exception) {
            return Line(false, "The microphone wouldn't open.", e.javaClass.simpleName)
        }
        return try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return Line(false, "The microphone wouldn't open.")
            rec.startRecording()
            val buf = ByteArray(3200)
            var peak = 0
            val end = SystemClock.elapsedRealtime() + 1000
            while (SystemClock.elapsedRealtime() < end) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) return Line(false, "The microphone stopped by itself.", "read $n")
                peak = maxOf(peak, peakOf(buf, n))
            }
            if (peak == 0) Line(false, "The microphone only hears silence. Another app may be using it.")
            else Line(true, "The microphone works")
        } catch (e: Exception) {
            Line(false, "The microphone wouldn't start.", e.javaClass.simpleName)
        } finally {
            rec.release()
        }
    }

    /** Opens the live connection and waits for Google to accept it. Returns the raw problem, or null. */
    internal fun checkLive(key: String, model: String, timeoutSec: Long = 12): String? {
        val latch = CountDownLatch(1)
        var problem: String? = "timeout waiting for the speech service"
        val session = GeminiLiveClient.startStream(key, model, "en-US", object : StreamListener {
            override fun onReady() { problem = null; latch.countDown() }
            override fun onTranscriptUpdate(committed: String, interim: String) {}
            override fun onFinalized(fullText: String) {}
            override fun onError(message: String, partialCommitted: String) { problem = message; latch.countDown() }
        })
        latch.await(timeoutSec, TimeUnit.SECONDS)
        session.cancel()
        return problem
    }

    /** Loudest sample in [length] bytes of 16-bit little-endian audio. */
    fun peakOf(pcm: ByteArray, length: Int): Int {
        var peak = 0
        for (i in 0 until length - 1 step 2) {
            peak = maxOf(peak, abs((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)))
        }
        return peak
    }
}
