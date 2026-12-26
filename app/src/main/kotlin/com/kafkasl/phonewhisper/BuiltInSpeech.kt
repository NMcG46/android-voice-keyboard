package com.kafkasl.phonewhisper

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Android's own offline speech recognition, for the first minutes while the app's better speech model is still
 * downloading. The app keeps recording by itself and only passes the sound on, so nothing is lost if this fails.
 */
@RequiresApi(33)
class BuiltInSpeech private constructor(ctx: Context, private val language: String, private val listener: StreamListener) : LiveStreamSession {
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "built-in-speech").apply { isDaemon = true } }
    private val toPhone: ParcelFileDescriptor
    private val sound: ParcelFileDescriptor.AutoCloseOutputStream
    private val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
    private var settled = ""
    private var guess = ""
    private var over = false
    private val tooSlow = Runnable { fail("built-in speech took too long") }

    internal val ear = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = listener.onReady()
        override fun onPartialResults(results: Bundle?) {
            if (over) return
            guess = words(results).ifEmpty { return }
            listener.onTranscriptUpdate(settled, guess)
        }
        override fun onSegmentResults(results: Bundle) {
            if (over) return
            settle(words(results))
            listener.onTranscriptUpdate(settled, "")
        }
        override fun onEndOfSegmentedSession() = end()
        override fun onResults(results: Bundle?) {
            settle(words(results))
            end()
        }
        override fun onError(error: Int) = fail("built-in speech error $error")
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    init {
        val pipe = ParcelFileDescriptor.createPipe()
        toPhone = pipe[0]
        sound = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        recognizer.setRecognitionListener(ear)
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, toPhone)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
            // Without this it stops at the first pause.
            .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE))
    }

    private fun words(results: Bundle?) =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    private fun settle(words: String) {
        settled = "$settled ${words.ifEmpty { guess }}".trim()
        guess = ""
    }

    // Written on its own thread, because a full pipe makes the writer wait.
    override fun sendPcm(pcm: ByteArray, length: Int) {
        val copy = pcm.copyOf(length)
        if (!writer.isShutdown) try { writer.execute { try { sound.write(copy) } catch (_: IOException) {} } } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    override fun finish() {
        closeSound()
        main.postDelayed(tooSlow, LONGEST_WAIT_MS)
    }

    override fun cancel() { main.post { close() } }

    private fun closeSound() {
        try { writer.execute { try { sound.close() } catch (_: IOException) {} } } catch (_: java.util.concurrent.RejectedExecutionException) {}
        writer.shutdown()
    }

    private fun end() {
        if (over) return
        val all = "$settled $guess".trim()
        close()
        listener.onFinalized(all)
    }

    private fun fail(why: String) {
        if (over) return
        val all = "$settled $guess".trim()
        close()
        listener.onError(why, all)
    }

    private fun close() {
        if (over) return
        over = true
        main.removeCallbacks(tooSlow)
        // Closing the reading end first frees a writer that is waiting on a full pipe.
        try { toPhone.close() } catch (_: IOException) {}
        closeSound()
        recognizer.destroy()
    }

    companion object {
        private const val LONGEST_WAIT_MS = 4000L

        fun isThere(ctx: Context) = Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)

        /** Null when this phone can't. On the main thread only. */
        fun start(ctx: Context, language: String, listener: StreamListener): LiveStreamSession? {
            if (Build.VERSION.SDK_INT < 33 || !isThere(ctx)) return null
            return try { BuiltInSpeech(ctx, language, listener) } catch (e: Exception) {
                Diag.log(ctx, "built-in speech didn't start: ${e.javaClass.simpleName}")
                null
            }
        }
    }
}
