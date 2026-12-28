package com.kafkasl.phonewhisper

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.os.Handler
import android.os.Looper
import android.os.Process
import helium314.keyboard.latin.voice.KeyboardDictation.Hearing
import okhttp3.Call
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Where a session gets its sound. Tests pass their own. */
interface AudioSource {
    /** Blocks until some audio is ready. Returns the number of bytes, or a negative number when it ends. */
    fun read(buffer: ByteArray): Int
    /** Called once, from the thread that reads. */
    fun release()
}

/**
 * One dictation from microphone to cleaned-up text, for callers that have no accessibility service, such as
 * a keyboard. It uses the same key, word list, style, tone and on-phone settings as the bubble.
 *
 * Call it from the main thread. Create one per dictation: start, then stop or cancel. After onError with
 * canRetry, retry sends the same recording again.
 */
class DictationSession internal constructor(
    context: Context,
    private val listener: Listener,
    private val textBefore: String,
    private val appPackage: String,
    private val readChat: ((app: String, done: (String) -> Unit) -> Unit)? = null,
    private val openMic: () -> AudioSource?
) {
    /**
     * [textBefore] is what the message box holds before the cursor, and [appPackage] the app it is in. Both only
     * help with unclear words. Leave them empty for private boxes. [readChat] reads what is on screen in that app. It is
     * only asked when the person has turned "Use the chat for context" on, and may answer from any thread or not at all.
     */
    constructor(context: Context, listener: Listener, textBefore: String = "", appPackage: String = "",
        readChat: ((app: String, done: (String) -> Unit) -> Unit)? = null) :
        this(context, listener, textBefore, appPackage, readChat, ::openMicrophone)

    /** Every call arrives on the main thread, except onLevel. Nothing arrives after cancel. */
    interface Listener {
        /** The microphone is open. The start tone, if any, may still be playing. */
        fun onListening() {}
        /**
         * What has been heard so far. Comes once more after onWorking with a first tidy-up, to show until onFinal.
         */
        fun onPartial(text: String) {}
        /** Loudness from 0 to 1, from a background thread. The bars use [meter] instead. */
        fun onLevel(level: Float) {}
        /** What the microphone picks up now, each time that changes. Begins as LISTENING. */
        fun onHearing(hearing: Hearing) {}
        /** Recording has stopped, and the text is being finished. */
        fun onWorking() {}
        /** [raw] is exactly what was heard, for an undo button. */
        fun onFinal(text: String, raw: String)
        /** Nobody spoke, most likely a bump. The session is over; close without a word. */
        fun onNothing() {}
        /** Where there is little room, show [Problem.Explained.short]. */
        fun onError(problem: Problem.Explained, canRetry: Boolean)
        /**
         * Comes seconds or minutes after onFinal, even after cancel(), when that text was missing words and the whole of it is known after
         * all. Put it in place of the first one if that is still in the box, and never while the person is typing.
         */
        fun onBetter(text: String) {}
    }

    private enum class State { NEW, RECORDING, WORKING, FAILED, OVER }

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val preset = ShortcutStore.defaultPreset(prefs)
    /** True when this dictation stays on the phone, by choice or because Google can't be used. */
    private var onPhone = AppPrefs.isOnPhone(prefs) || PhoneBackup.shouldUseNow(app)
    private val elevenLabs = AppPrefs.isElevenLabs(prefs)
    private val key = AppPrefs.activeSttApiKey(prefs)

    @Volatile private var state = State.NEW
    /** The live words so far. They are the result if nothing better comes. */
    @Volatile private var heard = ""
    @Volatile private var capturing = false
    @Volatile private var live: LiveStreamSession? = null
    private val audio = ByteArrayOutputStream()
    /** The same sound on the phone while it comes in, in case Android ends the app. Written and closed by the capture thread. */
    @Volatile private var onDisk: PcmWavFileRecorder? = null
    private val diskClosed = CountDownLatch(1)
    private var peak = 0
    private val voice = VoiceFocus(DictationPrefs.focusVoice(prefs), VoiceFocus.lastVoiceDb)
    /** The messages on screen, if the person lets them go along. */
    @Volatile private var chat = ""
    /** Words have come back since the capture thread last looked. */
    @Volatile private var newWords = false
    /** The live sound, for WaveView.meter. */
    val meter = SoundMeter()
    private var liveText: String? = null
    private var liveFailed = false
    /** Tries since the last words came in. */
    @Volatile private var reconnects = 0
    /** What was heard before the live connection dropped and came back. */
    @Volatile private var beforeDrop = ""
    private var repair: Repair? = null
    private var captureEnded = false
    private var call: Call? = null
    private val timeLimit = Runnable { stop() }
    private val timings = Timings()
    private var tone = StartTone.Playing(true)

    /** Returns false, after reporting why through onError, when dictation can't begin. */
    fun start(): Boolean {
        check(state == State.NEW) { "Create a new session for each dictation" }
        if (!SelfCheck.micAllowed(app)) {
            return refuse(Problem.Explained("The microphone isn't allowed yet", Problem.Fix.MICROPHONE, "Mic is off"))
        }
        if (onPhone) PhoneBackup.keepReady(app)
        if (onPhone && !PhoneBackup.canStart(app)) return refuse(PhoneBackup.NOT_YET)
        // Before the microphone, which takes a while to open. The tap is answered at once.
        tone = StartTone.play(app)
        val mic = openMic() ?: return refuse(Problem.Explained("The microphone wouldn't open. Another app may be using it.", short = "Mic is busy"))
        state = State.RECORDING
        capturing = true
        Diag.log(app, "session start")
        live = connect()
        if (!onPhone && preset.postProcess) {
            PostProcessor.warmUp(AppPrefs.cleanupBaseUrl(prefs))
            if (appPackage.isNotEmpty() && DictationPrefs.readChat(prefs)) readChat?.invoke(appPackage) { chat = it.takeLast(ScreenContextCapture.MAX_SCREEN_CHARS) }
        }
        main.postDelayed(timeLimit, DictationPrefs.maxSeconds(prefs) * 1000L)
        thread(name = "dictation-capture") { capture(mic) }
        return true
    }

    /** Ends recording. The text follows in onFinal. */
    fun stop() {
        if (state != State.RECORDING) return
        state = State.WORKING
        capturing = false
        timings.mark(Timings.Step.STOP)
        main.removeCallbacks(timeLimit)
        listener.onWorking()
        if (captureEnded) finishUp()
    }

    fun cancel() {
        if ((state == State.RECORDING || state == State.WORKING) && (heard.isNotBlank() || voice.voicedMs > 1000)) {
            save(heard, heard.ifBlank { null }, RecordingStore.STATUS_COMPLETED)
        } else if (state == State.RECORDING || state == State.WORKING) discard()
        // After onFinal, a repair goes on, because its words belong to a message that is already in the box.
        if (state != State.OVER) repair?.stop()
        state = State.OVER
        capturing = false
        main.removeCallbacksAndMessages(null)
        live?.cancel()
        live = null
        call?.cancel()
        call = null
    }

    fun retry() {
        if (state != State.FAILED) return
        repair?.stop()
        state = State.WORKING
        listener.onWorking()
        if (onPhone) transcribeOnPhone() else sendRecording()
    }

    private fun capture(mic: AudioSource) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            if (capturing) main.post { if (state == State.RECORDING) listener.onListening() }
            val focus = voice
            val sign = HearingSign()
            var hearing = Hearing.LISTENING
            val buffer = ByteArray(1024)
            onDisk = try { PcmWavFileRecorder(RecordingStore.createWavFile(app, clipId)) } catch (_: java.io.IOException) { null } // full: go on without
            while (capturing) {
                val n = mic.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                timings.mark(Timings.Step.MIC)
                peak = maxOf(peak, SelfCheck.peakOf(buffer, n))
                val quiet = tone.over
                if (quiet) focus.process(buffer, n)
                synchronized(audio) { audio.write(buffer, 0, n) }
                try { onDisk?.write(buffer, 0, n) } catch (_: java.io.IOException) { onDisk = null }
                if (quiet) {
                    meter.feed(buffer, n)
                    listener.onLevel(WaveView.levelOf(buffer, 0, n))
                    val words = newWords
                    newWords = false
                    val now = sign.feed(n / 32, focus.voicedMs, focus.faintMs, words, dead = peak == 0)
                    if (now != hearing) {
                        hearing = now
                        main.post { if (state == State.RECORDING) listener.onHearing(now) }
                    }
                }
                live?.sendPcm(buffer, n)
            }
        } finally {
            mic.release()
            try { onDisk?.finish() } catch (_: java.io.IOException) {}
            diskClosed.countDown()
        }
        main.post {
            captureEnded = true
            when (state) {
                State.WORKING -> finishUp()
                // The microphone ended by itself, so finish with what there is.
                State.RECORDING -> stop()
                else -> {}
            }
        }
    }

    private fun connect(): LiveStreamSession? {
        val events = object : StreamListener {
            override fun onReady() = timings.mark(Timings.Step.READY)

            override fun onTranscriptUpdate(committed: String, interim: String) {
                val text = listOf(beforeDrop, committed.trim(), interim.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                timings.words()
                reconnects = 0
                if (text.isNotEmpty()) heard = Heard.whole(text, heard)
                if (text.isNotEmpty()) newWords = true
                main.post { if (state == State.RECORDING && text.isNotEmpty()) listener.onPartial(text) }
            }

            override fun onFinalized(fullText: String) = onMain {
                liveText = "$beforeDrop $fullText".trim()
                if (state == State.WORKING && captureEnded) useLiveText()
            }

            override fun onError(message: String, partialCommitted: String) = onMain {
                Diag.log(app, "session live error: $message")
                live = null
                liveFailed = true
                beforeDrop = heard
                val hopeless = Problem.explain(message).fix == Problem.Fix.KEY || Problem.isLimit(message)
                if (state == State.RECORDING && !hopeless && !onPhone && reconnects++ < 4) {
                    main.postDelayed({ if (state == State.RECORDING && live == null) live = connect() }, 400L * reconnects)
                }
                if (state == State.WORKING && captureEnded) { if (onPhone) transcribeOnPhone() else if (heard.isNotBlank()) clean(heard, sure = false) else sendRecording() }
            }
        }
        return if (onPhone) {
            PhoneBackup.listen(app, preset.toBcp47(), events)
        } else if (elevenLabs) {
            ElevenLabsLiveClient.startStream(key, AppPrefs.elevenLabsStreamModel(prefs), preset.languageCode, events)
        } else {
            GeminiLiveClient.startStream(key, AppPrefs.streamingModel(prefs), preset.toBcp47(), events,
                DictationPrefs.words(prefs).map { it.canonical })
        }
    }

    private fun finishUp() {
        val size = synchronized(audio) { audio.size() }
        Diag.log(app, "session stop after $size bytes, loudest $peak")
        if (voice.voicedMs > 500) VoiceFocus.lastVoiceDb = voice.voiceDb
        when {
            size == 0 -> { heard = ""; nothing() }
            peak != 0 && voice.voicedMs < VoiceFocus.MIN_SPEECH_MS && Heard.wordsOf(heard).size <= 3 -> { heard = ""; nothing() }
            peak == 0 -> fail(Problem.Explained("Your phone sent only silence. Another app may be using the microphone.", short = "Mic is busy"), canRetry = false)
            live == null -> if (onPhone) transcribeOnPhone() else if (heard.isNotBlank()) clean(heard, sure = false) else sendRecording()
            else -> live?.finish()
        }
    }

    private fun useLiveText() {
        val complete = (live as? GeminiLiveClient.LiveSession)?.isComplete ?: true
        live = null
        val text = liveText.orEmpty()
        if (text.isEmpty()) { if (onPhone) transcribeOnPhone() else sendRecording() } else clean(text, sure = complete && !liveFailed && !Repair.looksShort(text, voice.voicedMs))
    }

    /** Sends the whole recording at once. Used when the live connection dropped or heard nothing. */
    private fun sendRecording() {
        val wav = wav(recording())
        val done: (RestResult) -> Unit = { result ->
            onMain {
                call = null
                val text = result.text?.trim().orEmpty()
                if (text.isNotEmpty()) clean(text) else googleFailed(result.error ?: "Connection timeout")
            }
        }
        call = if (elevenLabs) {
            ElevenLabsLiveClient.transcribeWav(wav, key, AppPrefs.elevenLabsRetryModel(prefs), preset.languageCode, done)
        } else {
            GeminiLiveClient.transcribeWav(wav, key, AppPrefs.retryModel(prefs), preset.languageCode, done)
        }
    }

    /** Lets the phone finish the job if it can, else explains. */
    private fun googleFailed(error: String) {
        if (GeminiLiveClient.heardNothing(error)) {
            // Words that were already on screen count for more than a service that says it heard none.
            return if (heard.isBlank()) nothing() else clean(heard)
        }
        val problem = Problem.explain(error)
        if (Problem.isLimit(error)) PhoneBackup.googleHitLimit()
        if (problem.fix == Problem.Fix.BACKUP && PhoneBackup.isReady(app)) {
            Diag.log(app, "session using the phone instead: $error")
            onPhone = true
            transcribeOnPhone()
        } else if (heard.isNotBlank()) {
            clean(heard, sure = false)
        } else {
            fail(problem, canRetry = true)
            if (problem.fix != Problem.Fix.KEY) tryAgainLater()
        }
    }

    private fun transcribeOnPhone() {
        if (!PhoneBackup.isReady(app)) {
            // Android's own recognition got some of it. The rest follows once the speech model is there.
            if (heard.isNotBlank()) return clean(heard, sure = false)
            fail(PhoneBackup.NOT_YET.copy(text = "Your words are saved. They appear when the speech download is done."), canRetry = true)
            return tryAgainLater()
        }
        thread(name = "dictation-on-phone") {
            val text = try {
                PhoneBackup.transcribe(app, floats(recording()))
            } catch (e: Throwable) { // also a phone that runs out of memory
                Diag.log(app, "session on-phone error: ${e.javaClass.simpleName}")
                null
            }
            onMain {
                when {
                    text == null && heard.isNotBlank() -> clean(heard)
                    text == null -> fail(Problem.Explained("The on-phone speech model isn't ready. Download it in Hold to Talk.", short = "Not ready"), canRetry = true)
                    text.isBlank() -> nothing()
                    else -> clean(text.trim())
                }
            }
        }
    }

    private fun clean(result: String, sure: Boolean = true) {
        val raw = Heard.whole(result, heard)
        if (!sure) {
            finish(quick(raw), raw)
            fillIn(raw)
            return
        }
        timings.mark(Timings.Step.WORDS)
        if (!preset.postProcess) return finish(raw, raw)
        val words = DictationPrefs.words(prefs)
        val offline = quick(raw)
        val cleanupKey = AppPrefs.effectiveCleanupApiKey(prefs)
        val style = DictationPrefs.style(prefs)
        val hints = ScreenContext(screenText = chat, textBeforeCursor = textBefore.takeLast(500), recentDictations = RecentWords.of(appPackage))
        if (onPhone || cleanupKey.isBlank() || hints.isEmpty() && Cleanup.isAlreadyClean(raw, offline, style, preset.languageCode)) {
            return finish(offline, raw)
        }
        listener.onPartial(offline)
        timings.cleanedByGoogle()
        // Late cleanup isn't worth waiting for.
        val giveUp = Runnable {
            if (state != State.WORKING) return@Runnable
            Diag.log(app, "session cleanup took too long")
            call?.cancel()
            call = null
            finish(offline, raw)
        }
        main.postDelayed(giveUp, CLEANUP_WAIT_MS)
        call = PostProcessor.process(
            rawText = raw,
            prompt = Cleanup.prompt(AppPrefs.cleanupPrompt(prefs), words, style),
            apiKey = cleanupKey,
            baseUrl = AppPrefs.cleanupBaseUrl(prefs),
            model = AppPrefs.cleanupModel(prefs),
            context = hints.takeUnless { it.isEmpty() },
            languageCode = preset.languageCode,
            names = words.map { it.canonical }
        ) { result ->
            main.removeCallbacks(giveUp)
            onMain {
                call = null
                if (result.error != null) Diag.log(app, "session cleanup used phone rules: ${result.error}")
                finish(result.text?.takeIf { it.isNotBlank() }?.let { Cleanup.lively(it, style) } ?: offline, raw)
            }
        }
    }

    private fun quick(raw: String) = Cleanup.offline(raw, DictationPrefs.words(prefs), punctuate = onPhone, style = DictationPrefs.style(prefs))

    private fun finish(text: String, raw: String) {
        state = State.OVER
        if (appPackage.isNotEmpty()) RecentWords.add(appPackage, text)
        timings.mark(Timings.Step.DONE)
        Diag.log(app, "session ${timings.summary()}")
        save(raw, text, RecordingStore.STATUS_COMPLETED)
        listener.onFinal(text, raw)
    }

    private fun refuse(problem: Problem.Explained): Boolean {
        state = State.OVER
        Diag.log(app, "session refused: ${problem.text}")
        listener.onError(problem, false)
        return false
    }

    private fun nothing() {
        if (heard.isNotBlank()) return clean(heard)
        live?.cancel()
        live = null
        state = State.OVER
        Diag.log(app, "session heard nothing")
        discard()
        listener.onNothing()
    }

    private fun fail(problem: Problem.Explained, canRetry: Boolean) {
        live?.cancel()
        live = null
        state = if (canRetry) State.FAILED else State.OVER
        save(heard, null, RecordingStore.STATUS_FAILED)
        Diag.log(app, "session failed: ${problem.text}")
        listener.onError(problem, canRetry)
    }

    /** Keeps sending a recording that gave no words at all, so the text comes even if nobody taps to retry. */
    private fun tryAgainLater() {
        val wav = wav(recording())
        repair = Repair(app, preset, "", { wav }) { text ->
            if (state == State.FAILED) {
                state = State.WORKING
                clean(text)
            }
        }.also { it.start() }
    }

    private fun fillIn(raw: String) {
        val wav = wav(recording())
        repair = Repair(app, preset, raw, { wav }) { whole ->
            val quick = quick(whole)
            save(whole, quick, RecordingStore.STATUS_COMPLETED)
            listener.onBetter(quick)
        }.also { it.start() }
    }

    /** Runs [block] on the main thread unless the session has ended by then. */
    private fun onMain(block: () -> Unit) {
        main.post { if (state != State.OVER) block() }
    }

    /** Keeps the recording under Recent dictations, so nothing said is ever gone for good. */
    private fun save(raw: String, text: String?, status: String) {
        val pcm = recording()
        if (pcm.isEmpty()) return
        val clip = SavedClip(clipId, RecordingStore.createWavFile(app, clipId).absolutePath, System.currentTimeMillis(), pcm.size / (RATE * 2),
            preset.id, preset.badge, preset.languageCode, raw, text, status, liveDraftText = heard)
        thread(name = "dictation-save") {
            try {
                val file = java.io.File(clip.wavPath)
                diskClosed.await(5, TimeUnit.SECONDS)
                if (file.length() != pcm.size + WAV_HEADER) PcmWavFileRecorder(file).run { write(pcm); finish() }
                RecordingStore.upsertClip(app, clip)
            } catch (e: java.io.IOException) {
                Diag.log(app, "couldn't save the recording: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Nobody said anything, so nothing is kept. */
    private fun discard() {
        thread(name = "dictation-discard") {
            diskClosed.await(5, TimeUnit.SECONDS)
            onDisk?.abortAndDelete()
            RecordingStore.createWavFile(app, clipId).delete() // also what's left of one the phone had no room for
        }
    }

    private val clipId = RecordingStore.newClipId()

    private fun recording(): ByteArray = synchronized(audio) { audio.toByteArray() }

    internal companion object {
        private const val RATE = 16000
        private const val WAV_HEADER = 44L
        private const val CLEANUP_WAIT_MS = 2000L

        @SuppressLint("MissingPermission")
        private fun openMicrophone(): AudioSource? {
            val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 16384)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, size)
            } catch (_: Exception) {
                return null
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return null
            }
            // Points the phone's microphones at the person holding it, on phones that can.
            try { rec.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER) } catch (_: RuntimeException) {}
            return object : AudioSource {
                private var started = false

                override fun read(buffer: ByteArray): Int {
                    if (!started) {
                        started = true
                        try { rec.startRecording() } catch (_: IllegalStateException) { return -1 }
                    }
                    return rec.read(buffer, 0, buffer.size)
                }

                override fun release() = rec.release()
            }
        }

        fun wav(pcm: ByteArray): ByteArray {
            val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(pcm.size)
            return header.array() + pcm
        }

        fun floats(pcm: ByteArray) = FloatArray(pcm.size / 2) { i ->
            ((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)) / 32768f
        }
    }
}
