package com.kafkasl.phonewhisper

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object GeminiLiveClient {
    /** Replaced in tests. */
    internal var wsEndpoint =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    /** Replaced in tests. */
    internal var restBase =
        "https://generativelanguage.googleapis.com/v1beta/models"

    /** About 15 seconds, for a slow connection. */
    private const val MAX_PRE_SETUP_CHUNKS = 240
    /** 64 ms of sound. Every message carries about 200 bytes of wrapping, so fewer of them saves data and battery. */
    private const val SEND_BYTES = 2048
    /** How long to wait after the last sign of life from Google once the person has stopped. */
    private const val FINISH_TIMEOUT_MS = 2200L
    /** The same wait when live words have already arrived, so only the last few can be missing. */
    private const val SHORT_FINISH_MS = 1400L
    /** The longest wait after the end once there are words, even while Google is still sending guesses. */
    private const val LONGEST_FINISH_MS = 3000L
    /** The finished text is here. Google's "done" message normally follows within a few milliseconds. */
    private const val SETTLE_MS = 250L
    private const val MAX_VOCABULARY = 100
    private const val HEARD_NOTHING = "no speech heard"
    /** True when Google answered that the recording holds no words. */
    fun heardNothing(error: String) = HEARD_NOTHING in error

    private const val NO_SPEECH = "NO_SPEECH"

    /** Set when Google turns down the full setup, so the next dictation uses the plainest one. */
    @Volatile internal var plainSetup = false

    private val wsClient by lazy { Net.client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build() }

    private val restClient by lazy { Net.client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build() }

    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "gemini-live-timer").apply { isDaemon = true }
    }

    sealed class ServerEvent {
        data object SetupComplete : ServerEvent()
        data class Interim(val text: String) : ServerEvent()
        data class FinalSegment(val text: String) : ServerEvent()
        data object GenerationComplete : ServerEvent()
        data class Error(val message: String) : ServerEvent()
    }

    fun normalizeModel(model: String): String {
        val m = model.trim()
        return if (m.startsWith("models/")) m else "models/$m"
    }

    /**
     * With [manual], this app says when talking starts and ends. Google then never cuts a sentence at a pause,
     * and always answers quickly at the end, even after a silence.
     */
    fun buildSetupJson(
        model: String,
        languageBcp47: String?,
        vocabulary: List<String> = emptyList(),
        manual: Boolean = false
    ): String {
        val transcriptionCfg = JSONObject()
        if (!languageBcp47.isNullOrBlank()) {
            transcriptionCfg.put("languageCodes", JSONArray().put(languageBcp47))
        }
        if (vocabulary.isNotEmpty()) {
            transcriptionCfg.put("customVocabulary", JSONArray(vocabulary.take(MAX_VOCABULARY)))
        }
        val setup = JSONObject().apply {
            put("model", normalizeModel(model))
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("TEXT"))
            })
            put("inputAudioTranscription", transcriptionCfg)
            if (manual) {
                put("realtimeInputConfig", JSONObject()
                    .put("automaticActivityDetection", JSONObject().put("disabled", true)))
            }
        }
        return JSONObject().put("setup", setup).toString()
    }

    fun buildAudioChunkJson(pcm: ByteArray, length: Int = pcm.size): String {
        val slice = if (length == pcm.size) pcm else pcm.copyOf(length)
        // Written by hand because this runs all through a dictation, and JSONObject escapes every slash in the sound.
        return AUDIO_START + Base64.getEncoder().encodeToString(slice) + AUDIO_END
    }

    private const val AUDIO_START = "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\""
    private const val AUDIO_END = "\"}}}"

    fun buildAudioStreamEndJson(): String =
        JSONObject()
            .put("realtimeInput", JSONObject().put("audioStreamEnd", true))
            .toString()

    fun buildActivityJson(start: Boolean): String =
        JSONObject()
            .put("realtimeInput", JSONObject().put(if (start) "activityStart" else "activityEnd", JSONObject()))
            .toString()

    private fun wordsOf(text: String) = Heard.wordsOf(text)
    private fun plain(word: String) = word.lowercase().filter { it.isLetterOrDigit() }
    private fun startsWith(words: List<String>, start: List<String>) =
        words.size >= start.size && start.indices.all { plain(words[it]) == plain(start[it]) }

    /**
     * The part of [interim] that comes after [committed]. Google sometimes repeats the finished words in its
     * running guess, either all of them or just the last few.
     */
    internal fun newWords(committed: String, interim: String): String {
        val done = wordsOf(committed)
        val guess = wordsOf(interim)
        if (done.isEmpty()) return interim.trim()
        if (startsWith(guess, done)) return guess.drop(done.size).joinToString(" ")
        for (n in minOf(5, done.size, guess.size) downTo 2) {
            if (startsWith(guess, done.takeLast(n))) return guess.drop(n).joinToString(" ")
        }
        return interim.trim()
    }

    fun parseServerMessage(json: String): List<ServerEvent> {
        val events = mutableListOf<ServerEvent>()
        try {
            val obj = JSONObject(json)
            if (obj.has("setupComplete")) {
                events.add(ServerEvent.SetupComplete)
            }
            if (obj.has("error")) {
                val err = obj.optJSONObject("error")
                val msg = err?.optString("message")?.takeIf { it.isNotBlank() } ?: "Server error"
                events.add(ServerEvent.Error(msg))
            }
            val sc = obj.optJSONObject("serverContent")
            if (sc != null) {
                val interim = sc.optJSONObject("interimInputTranscription")?.optString("text")
                if (!interim.isNullOrEmpty()) {
                    events.add(ServerEvent.Interim(interim))
                }
                val finalTr = sc.optJSONObject("inputTranscription")?.optString("text")
                if (!finalTr.isNullOrEmpty()) {
                    events.add(ServerEvent.FinalSegment(finalTr))
                }
                if (sc.optBoolean("generationComplete", false)) {
                    events.add(ServerEvent.GenerationComplete)
                }
            }
        } catch (_: Exception) {}
        return events
    }

    fun parseRestResponse(json: String): RestResult = try {
        val obj = JSONObject(json)
        when {
            obj.has("candidates") -> {
                val candidates = obj.getJSONArray("candidates")
                if (candidates.length() > 0) {
                    val parts = candidates.getJSONObject(0)
                        .optJSONObject("content")
                        ?.optJSONArray("parts")
                    val sb = StringBuilder()
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val t = parts.getJSONObject(i).optString("text", "")
                            if (t.isNotEmpty()) sb.append(t)
                        }
                    }
                    val text = sb.toString().trim()
                    if (NO_SPEECH in text) RestResult(null, HEARD_NOTHING)
                    else if (text.isNotEmpty()) RestResult(text, null)
                    else RestResult(null, "Empty transcription response")
                } else {
                    RestResult(null, "No candidates in response")
                }
            }
            obj.has("error") -> RestResult(null, obj.getJSONObject("error").optString("message", "API error"))
            else -> RestResult(null, "Unknown response format")
        }
    } catch (e: Exception) {
        RestResult(null, e.message ?: "Parse error")
    }

    class LiveSession internal constructor(
        private val model: String,
        private val languageBcp47: String?,
        private val vocabulary: List<String>,
        private val listener: StreamListener
    ) : LiveStreamSession {
        private var ws: WebSocket? = null
        private val pendingChunks = ArrayDeque<String>()
        private val gathering = ByteArray(SEND_BYTES)
        private var gathered = 0
        private val committedSegments = mutableListOf<String>()
        private var interimText: String = ""
        /** The last guess, kept after the finished text arrives in case that text stops short. */
        private var lastInterim = ""
        /** Guesses that Google dropped by starting over before it had finished them. */
        private var stranded = ""
        /** The fullest text so far, so a finished text that stops short can be completed. */
        private var fullest = ""
        private val manual = !plainSetup
        private var finalAfterStop = false
        private var setupComplete = false
        private var finishRequested = false
        private var streamEndSent = false
        private val terminated = AtomicBoolean(false)
        private var finishTimer: ScheduledFuture<*>? = null
        private var endSentAt = 0L

        /** False when the text had to be pieced together, because Google never sent a finished version of all of it. */
        @get:Synchronized val isComplete: Boolean
            get() = committedSegments.isNotEmpty() && wordsOf(currentCommittedText()).size + 2 > wordsOf(fullest).size

        internal fun attach(webSocket: WebSocket) {
            val over = synchronized(this) { if (!terminated.get()) ws = webSocket; terminated.get() }
            if (over) webSocket.cancel()
        }

        internal fun onOpen(webSocket: WebSocket) {
            if (terminated.get()) {
                webSocket.close(1000, "cancelled")
                return
            }
            synchronized(this) { ws = webSocket }
            webSocket.send(
                if (manual) buildSetupJson(model, languageBcp47, vocabulary, manual = true)
                else buildSetupJson(model, languageBcp47)
            )
        }

        @Synchronized
        override fun sendPcm(pcm: ByteArray, length: Int) {
            if (terminated.get() || finishRequested || length <= 0) return
            var from = 0
            while (from < length) {
                val n = minOf(length - from, SEND_BYTES - gathered)
                System.arraycopy(pcm, from, gathering, gathered, n)
                gathered += n
                from += n
                if (gathered == SEND_BYTES) sendGathered()
            }
        }

        private fun sendGathered() {
            if (gathered == 0) return
            val frame = buildAudioChunkJson(gathering, gathered)
            gathered = 0
            if (setupComplete) {
                ws?.send(frame)
            } else {
                if (pendingChunks.size >= MAX_PRE_SETUP_CHUNKS) pendingChunks.removeFirst()
                pendingChunks.addLast(frame)
            }
        }

        @Synchronized
        override fun finish() {
            if (terminated.get() || finishRequested) return
            sendGathered()
            finishRequested = true
            if (setupComplete) sendEnd()
            scheduleFinishTimeout()
        }

        private fun sendEnd() {
            if (streamEndSent) return
            streamEndSent = true
            endSentAt = System.nanoTime()
            ws?.send(if (manual) buildActivityJson(start = false) else buildAudioStreamEndJson())
        }

        override fun cancel() {
            if (!terminated.compareAndSet(false, true)) return
            synchronized(this) {
                finishTimer?.cancel(false)
                finishTimer = null
                pendingChunks.clear()
                ws?.close(1000, "cancelled")
                ws = null
            }
        }

        @Synchronized
        fun currentCommittedText(): String = committedSegments.joinToString(" ").trim()

        @Synchronized
        fun currentFullText(): String = Heard.whole(textSoFar(), fullest)

        private fun textSoFar(): String {
            val c = currentCommittedText()
            val i = newWords(c, interimText)
            if (c.isNotEmpty() && i.isEmpty()) {
                val guess = wordsOf(lastInterim)
                val done = wordsOf(c)
                return if (guess.size >= done.size + 2 && startsWith(guess, done)) {
                    "$c ${guess.drop(done.size).joinToString(" ")}"
                } else c
            }
            return "$c $i".trim()
        }

        internal fun onServerText(raw: String) {
            if (terminated.get()) return
            val events = parseServerMessage(raw)
            var readyCallback = false
            var updatePair: Pair<String, String>? = null
            var finalizedText: String? = null
            var errorPair: Pair<String, String>? = null

            synchronized(this) {
                if (terminated.get()) return
                for (ev in events) {
                    when (ev) {
                        is ServerEvent.SetupComplete -> {
                            setupComplete = true
                            if (manual) ws?.send(buildActivityJson(start = true))
                            while (pendingChunks.isNotEmpty()) {
                                ws?.send(pendingChunks.removeFirst())
                            }
                            if (finishRequested) {
                                sendEnd()
                                scheduleFinishTimeout()
                            }
                            readyCallback = true
                        }
                        is ServerEvent.Interim -> if (!finalAfterStop) {
                            if (Heard.startedOver(interimText, ev.text)) stranded = "$stranded $interimText".trim()
                            interimText = ev.text
                            lastInterim = ev.text
                            val committed = "${currentCommittedText()} $stranded".trim()
                            updatePair = committed to newWords(committed, interimText)
                            val all = "$committed ${updatePair!!.second}".trim()
                            if (wordsOf(all).size >= wordsOf(fullest).size) fullest = all
                            // Google is still catching up, so give it longer.
                            if (streamEndSent) scheduleFinishTimeout()
                        }
                        is ServerEvent.FinalSegment -> {
                            val clean = ev.text.trim()
                            if (clean.isNotEmpty()) committedSegments.add(clean)
                            interimText = ""
                            stranded = ""
                            updatePair = Heard.whole(currentCommittedText(), fullest) to ""
                            if (streamEndSent) {
                                finalAfterStop = manual
                                // A long message comes in several pieces, so wait on while words are still missing.
                                scheduleFinishTimeout(if (manual && isComplete) SETTLE_MS else FINISH_TIMEOUT_MS)
                            }
                        }
                        is ServerEvent.GenerationComplete -> {
                            if (finishRequested && terminated.compareAndSet(false, true)) {
                                finishTimer?.cancel(false)
                                finishTimer = null
                                finalizedText = currentFullText()
                                ws?.close(1000, "done")
                                ws = null
                            }
                        }
                        is ServerEvent.Error -> {
                            if (terminated.compareAndSet(false, true)) {
                                finishTimer?.cancel(false)
                                finishTimer = null
                                errorPair = ev.message to currentFullText()
                                ws?.close(1000, "error")
                                ws = null
                            }
                        }
                    }
                }
            }

            if (readyCallback) listener.onReady()
            updatePair?.let { (c, i) -> listener.onTranscriptUpdate(c, i) }
            finalizedText?.let { listener.onFinalized(it) }
            errorPair?.let { (msg, partial) -> listener.onError(msg, partial) }
        }

        internal fun onFailure(reason: String) {
            var partial = ""
            if (!terminated.compareAndSet(false, true)) return
            synchronized(this) {
                finishTimer?.cancel(false)
                finishTimer = null
                partial = currentFullText()
                ws = null
            }
            listener.onError(reason, partial)
        }

        internal fun onClosed(code: Int, reason: String) {
            if (!terminated.compareAndSet(false, true)) return
            var finishText: String? = null
            var errorMsg: String? = null
            var partial = ""
            synchronized(this) {
                finishTimer?.cancel(false)
                finishTimer = null
                partial = currentFullText()
                ws = null
                // Anything but a key problem this early means Google didn't like the setup itself.
                if (manual && !setupComplete && code == 1007 && Problem.explain(reason).fix == Problem.Fix.NONE) plainSetup = true
                if (finishRequested && (partial.isNotEmpty() || code == 1000)) {
                    finishText = partial
                } else {
                    errorMsg = reason.ifBlank { "Connection closed ($code)" }
                }
            }
            if (finishText != null) listener.onFinalized(finishText!!)
            else if (errorMsg != null) listener.onError(errorMsg!!, partial)
        }

        private fun scheduleFinishTimeout(longest: Long = FINISH_TIMEOUT_MS) {
            finishTimer?.cancel(false)
            val afterMs = if (streamEndSent && manual && currentFullText().isNotEmpty()) {
                val waited = (System.nanoTime() - endSentAt) / 1_000_000
                minOf(longest, SHORT_FINISH_MS, LONGEST_FINISH_MS - waited).coerceAtLeast(SETTLE_MS)
            } else longest
            finishTimer = scheduler.schedule({
                if (!terminated.compareAndSet(false, true)) return@schedule
                val finalStr: String
                synchronized(this) {
                    finalStr = currentFullText()
                    ws?.close(1000, "timeout_done")
                    ws = null
                }
                listener.onFinalized(finalStr)
            }, afterMs, TimeUnit.MILLISECONDS)
        }
    }

    fun startStream(
        apiKey: String,
        model: String,
        languageBcp47: String?,
        listener: StreamListener,
        vocabulary: List<String> = emptyList()
    ): LiveSession {
        val session = LiveSession(model, languageBcp47, vocabulary, listener)
        val request = Request.Builder()
            .url("$wsEndpoint?key=$apiKey")
            .build()
        // Not on the main thread, where it would hold up the live mic.
        Net.later { session.attach(wsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                session.onOpen(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                session.onServerText(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                session.onServerText(bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = response?.let { "HTTP ${it.code} ${it.message}" } ?: t.message ?: "Network error"
                session.onFailure(msg)
            }

            // Google reports a bad key or model by closing. onClosed only follows once this side closes too.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                session.onClosed(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                session.onClosed(code, reason)
            }
        })) }
        return session
    }

    fun transcribeWav(
        wavBytes: ByteArray,
        apiKey: String,
        model: String,
        languageCode: String,
        callback: (RestResult) -> Unit
    ): Call {
        val langHint = when (languageCode.lowercase()) {
            "en" -> " in English"
            "es" -> " in Spanish"
            "ca" -> " in Catalan"
            else -> ""
        }
        val prompt = "Transcribe this audio verbatim$langHint. Write only words you clearly hear from the main speaker, and never guess or add any. " +
            "Output only the transcript text. If there is no clear speech, output exactly $NO_SPEECH."
        val parts = JSONArray().apply {
            put(JSONObject().put("text", prompt))
            put(JSONObject().put("inlineData", JSONObject().apply {
                put("mimeType", "audio/wav")
                put("data", Base64.getEncoder().encodeToString(wavBytes))
            }))
        }
        val bodyJson = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0))
        val cleanModel = model.trim().removePrefix("models/")
        val request = Request.Builder()
            .url("$restBase/$cleanModel:generateContent?key=$apiKey")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val call = restClient.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) return
                callback(RestResult(null, e.message ?: "Network error"))
            }

            override fun onResponse(call: Call, response: Response) {
                if (call.isCanceled()) return
                val raw = response.body?.string() ?: ""
                if (!response.isSuccessful && raw.isBlank()) {
                    callback(RestResult(null, "HTTP ${response.code}"))
                    return
                }
                callback(parseRestResponse(raw))
            }
        })
        return call
    }
}
