package com.kafkasl.phonewhisper

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.Call
import kotlin.concurrent.thread

/**
 * Fills in what a dictation is missing, without asking anyone for anything. When Google was cut off or stopped
 * early, the live words stay where they are and the whole recording is sent again, for a few minutes if needed.
 */
class Repair(
    private val app: Context,
    private val preset: ShortcutPreset,
    private val heard: String,
    /** The recording as a WAV file. Called on a background thread. */
    private val wav: () -> ByteArray?,
    /** Gets the whole text, on the main thread. Not called when there is nothing better than what was [heard]. */
    private val done: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    private var call: Call? = null
    private var tries = 0
    private var over = false
    private var stopWaiting: () -> Unit = {}

    fun start() {
        synchronized(working) { working[this] = SystemClock.elapsedRealtime() }
        main.post(::attempt)
    }

    fun stop() {
        over = true
        synchronized(working) { working.remove(this) }
        call?.cancel()
        stopWaiting()
        main.removeCallbacksAndMessages(null)
    }

    private fun attempt() {
        if (over) return
        thread(name = "dictation-repair") {
            val bytes = try { wav() } catch (_: java.io.IOException) { null }
            main.post {
                when {
                    over -> {}
                    bytes == null || bytes.size <= 44 -> stop()
                    // Without a key, the recording waits for the speech model if that is still on its way.
                    AppPrefs.isOnPhone(prefs) -> if (PhoneBackup.isReady(app)) onPhone(bytes) else stopWaiting = PhoneBackup.whenReady(app, ::attempt)
                    else -> send(bytes)
                }
            }
        }
    }

    private fun send(bytes: ByteArray) {
        val key = AppPrefs.activeSttApiKey(prefs)
        val answer: (RestResult) -> Unit = { result -> main.post { if (!over) take(result, bytes) } }
        call = if (AppPrefs.isElevenLabs(prefs)) {
            ElevenLabsLiveClient.transcribeWav(bytes, key, AppPrefs.elevenLabsRetryModel(prefs), preset.languageCode, answer)
        } else {
            GeminiLiveClient.transcribeWav(bytes, key, AppPrefs.retryModel(prefs), preset.languageCode, answer)
        }
    }

    private fun take(result: RestResult, bytes: ByteArray) {
        val text = result.text?.trim().orEmpty()
        val error = result.error.orEmpty()
        when {
            text.isNotEmpty() -> finish(text)
            GeminiLiveClient.heardNothing(error) || Problem.explain(error).fix == Problem.Fix.KEY -> { log("gave up: $error"); stop() }
            PhoneBackup.isReady(app) -> onPhone(bytes)
            tries < waits.size -> main.postDelayed(::attempt, waits[tries++])
            else -> { log("gave up after $tries tries: $error"); stop() }
        }
    }

    private fun onPhone(bytes: ByteArray) {
        thread(name = "dictation-repair") {
            val text = try {
                PhoneBackup.transcribe(app, FloatArray((bytes.size - 44) / 2) { i ->
                    val at = 44 + i * 2
                    ((bytes[at + 1].toInt() shl 8) or (bytes[at].toInt() and 0xFF)).toShort() / 32768f
                })
            } catch (e: Throwable) { // also a phone that runs out of memory
                log("on-phone error: ${e.javaClass.simpleName}")
                null
            }
            main.post { if (!over) if (text.isNullOrBlank()) stop() else finish(text.trim()) }
        }
    }

    private fun finish(text: String) {
        over = true
        val whole = Heard.whole(text, heard)
        log("found ${Heard.wordsOf(whole).size} words, had ${Heard.wordsOf(heard).size}, after $tries waits")
        done(whole)
        // The words still have to find their way into the box.
        main.postDelayed({ synchronized(working) { working.remove(this) } }, PUTTING_BACK_MS)
    }

    private fun log(what: String) = Diag.log(app, "repair: $what")

    companion object {
        internal var waits = listOf(2_000L, 6_000L, 15_000L, 45_000L, 120_000L)
        private const val SLOWEST_SPEECH = 0.8
        private const val PUTTING_BACK_MS = 60_000L
        /** Without a key, a repair can wait for a download for days. The recording is kept, so that holds nothing up. */
        private const val LONGEST_MS = 10 * 60_000L
        internal val working = mutableMapOf<Repair, Long>()

        /** True while missing words are on their way. An update now would lose them. */
        fun isWorking() = synchronized(working) { working.values.any { SystemClock.elapsedRealtime() - it < LONGEST_MS } }

        /** True when there are far fewer words than that much talking holds, so some are probably missing. */
        fun looksShort(text: String, voicedMs: Int) = voicedMs > 6000 && Heard.wordsOf(text).size < voicedMs / 1000 * SLOWEST_SPEECH
    }
}
