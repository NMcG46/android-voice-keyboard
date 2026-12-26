package com.kafkasl.phonewhisper

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Local on-device transcription via sherpa-onnx.
 * Models are loaded from the app's external files dir.
 */
class LocalTranscriber private constructor(private val config: OfflineRecognizerConfig, private val maxSeconds: Double?) {
    /** The model in memory. It takes hundreds of megabytes, so it leaves again after [IDLE_MS] without work. */
    private var loaded: OfflineRecognizer? = null
    private var letGo: ScheduledFuture<*>? = null

    /** Loads the model now, so it is ready by the time the person stops talking. Slow. */
    @Synchronized fun prepare(): OfflineRecognizer {
        letGo?.cancel(false)
        letGo = timer.schedule(::release, IDLE_MS, TimeUnit.MILLISECONDS)
        return loaded ?: OfflineRecognizer(assetManager = null, config = config).also { loaded = it }
    }

    @Synchronized fun release() {
        letGo?.cancel(false)
        loaded?.release()
        loaded = null
    }

    /** Transcribe raw PCM float samples. Blocking — call from background thread. */
    @Synchronized fun transcribe(samples: FloatArray, sampleRate: Int = 16000): String {
        val recognizer = prepare()
        try {
            return transcribe(recognizer, samples, sampleRate)
        } finally {
            prepare() // starts the idle time over
        }
    }

    private fun transcribe(recognizer: OfflineRecognizer, samples: FloatArray, sampleRate: Int): String {
        if (maxSeconds == null) return transcribePiece(recognizer, samples, sampleRate)
        return joinPieces(pieces(samples, sampleRate, maxSeconds).map { transcribePiece(recognizer, samples.copyOfRange(it.first, it.last + 1), sampleRate) })
    }

    private fun transcribePiece(recognizer: OfflineRecognizer, samples: FloatArray, sampleRate: Int): String {
        val stream = recognizer.createStream()
        stream.acceptWaveform(samples, sampleRate)
        recognizer.decode(stream)
        val result = recognizer.getResult(stream)
        stream.release()
        return NotSpeech.strip(result.text.trim())
    }

    companion object {
        private const val TAG = "LocalTranscriber"
        private const val IDLE_MS = 3 * 60 * 1000L
        private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "speech-model-idle").apply { isDaemon = true } }
        /**
         * The most sound to read at once. Memory grows quickly with length: a whole minute takes 1.5 GB, and pieces of
         * this length 0.65 GB with nearly the same words.
         */
        const val PIECE_SECONDS = 12.0
        /** Moonshine returns nothing at all for anything longer than about nine seconds. */
        private const val MOONSHINE_SECONDS = 8.5

        /** Splits long audio at its quietest moments, and leaves out silence at both ends. */
        internal fun pieces(samples: FloatArray, rate: Int, maxSeconds: Double): List<IntRange> {
            val step = rate / 50
            val loud = FloatArray(samples.size / step) { i ->
                var sum = 0f
                for (k in i * step until (i + 1) * step) sum += samples[k] * samples[k]
                sum
            }
            val threshold = (loud.maxOrNull() ?: 0f) * 1e-4f
            val margin = 10
            val first = loud.indexOfFirst { it > threshold }
            if (first < 0) return emptyList()
            var at = (first - margin).coerceAtLeast(0) * step
            val end = minOf(samples.size, (loud.indexOfLast { it > threshold } + 1 + margin) * step)
            val most = (maxSeconds * rate).toInt()
            return buildList {
                while (end - at > most) {
                    val cut = quietest(samples, at + most / 2, at + most, rate)
                    add(at until cut)
                    at = cut
                }
                if (end > at) add(at until end)
            }
        }

        /** The middle of the quietest tenth of a second between [from] and [to]. */
        internal fun quietest(samples: FloatArray, from: Int, to: Int, rate: Int): Int {
            val step = rate / 50
            val steps = from / step until to / step - 5
            val loud = DoubleArray(steps.last + 6 - steps.first) { n ->
                val i = (n + steps.first) * step
                var sum = 0.0
                for (k in i until minOf(i + step, samples.size)) sum += samples[k] * samples[k]
                sum
            }
            val best = steps.minByOrNull { i -> (0 until 5).sumOf { loud[i - steps.first + it] } } ?: steps.last
            return (best + 2) * step
        }

        /** Each piece comes back as its own sentence, so a full stop before a small letter was only the cut. */
        internal fun joinPieces(pieces: List<String>): String = pieces.filter { it.isNotBlank() }.fold("") { all, next ->
            when {
                all.isEmpty() -> next
                next.first().isLowerCase() -> "${all.trimEnd('.')} $next"
                else -> "$all $next"
            }
        }

        /** Find available model dirs under the app's files/models/ dir, ordered by catalog priority. */
        fun availableModels(ctx: Context): List<String> {
            val modelsDir = File(ctx.filesDir, "models")
            if (!modelsDir.exists()) return emptyList()
            val dirs = modelsDir.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: return emptyList()
            val catalogOrder = MODEL_CATALOG.map { it.archive }
            val ordered = catalogOrder.filter { it in dirs }
            val extra = dirs.filterNot { it in catalogOrder }
            return ordered + extra
        }

        /** Create a LocalTranscriber for the given model directory name. Returns null on failure. */
        fun create(ctx: Context, modelName: String): LocalTranscriber? {
            val modelDir = File(ctx.filesDir, "models/$modelName")
            if (!modelDir.exists()) {
                Log.e(TAG, "Model dir not found: $modelDir")
                return null
            }

            val config = detectModelConfig(modelDir) ?: run {
                Log.e(TAG, "Could not detect model type in $modelDir")
                return null
            }

            return try {
                LocalTranscriber(config, when {
                    config.modelConfig.moonshine.encoder.isNotEmpty() -> MOONSHINE_SECONDS
                    config.modelConfig.nemo.model.isNotEmpty() -> PIECE_SECONDS
                    else -> null
                }).also {
                    it.prepare()
                    Log.i(TAG, "Loaded model: $modelName on ${Cores.fast} cores")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load model: ${e.message}")
                null
            }
        }

        /** Auto-detect model type from files present in the directory. */
        internal fun detectModelConfig(dir: File): OfflineRecognizerConfig? {
            val p = dir.absolutePath
            val tokens = dir.listFiles()?.firstOrNull { it.name.endsWith("tokens.txt") }?.absolutePath
                ?: return null
            val threads = Cores.fast

            // Moonshine v2 (encoder + one merged decoder file, no preprocess.onnx)
            val mergedDecoder = findFile(p, "merged")
            if (mergedDecoder != null) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            encoder = findFile(p, "encoder") ?: return null,
                            mergedDecoder = mergedDecoder,
                        ),
                        tokens = tokens,
                        numThreads = threads,
                    )
                )
            }

            // Moonshine v1 (has preprocess.onnx)
            if (File("$p/preprocess.onnx").exists()) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            preprocessor = "$p/preprocess.onnx",
                            encoder = findFile(p, "encode") ?: return null,
                            uncachedDecoder = findFile(p, "uncached_decode") ?: return null,
                            cachedDecoder = findFile(p, "cached_decode") ?: return null,
                        ),
                        tokens = tokens,
                        numThreads = threads,
                    )
                )
            }

            // NeMo transducer / Parakeet TDT (has encoder + decoder + joiner)
            val encoder = findFile(p, "encoder")
            val decoder = findFile(p, "decoder")
            val joiner = findFile(p, "joiner")
            if (encoder != null && decoder != null && joiner != null) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = encoder,
                            decoder = decoder,
                            joiner = joiner,
                        ),
                        tokens = tokens,
                        numThreads = threads,
                        modelType = "nemo_transducer",
                    )
                )
            }

            // Whisper (has encoder + decoder, no joiner; supports multilingual auto-detect via language="")
            if (encoder != null && decoder != null) {
                val isEnglishOnly = dir.name.contains(".en")
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = encoder,
                            decoder = decoder,
                            language = if (isEnglishOnly) "en" else "",
                            task = "transcribe",
                        ),
                        tokens = tokens,
                        numThreads = threads,
                        modelType = "whisper",
                    )
                )
            }

            // NeMo CTC (single model.onnx / model.int8.onnx)
            val ctcModel = findFile(p, "model")
            if (ctcModel != null) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        nemo = OfflineNemoEncDecCtcModelConfig(model = ctcModel),
                        tokens = tokens,
                        numThreads = threads,
                    )
                )
            }

            return null
        }

        /** Find model file matching keyword (prefer int8 quantized; handles prefixes like turbo-encoder.int8.onnx). */
        internal fun findFile(dir: String, keyword: String): String? {
            val files = File(dir).listFiles()?.filter {
                (it.name.endsWith(".onnx") || it.name.endsWith(".ort")) &&
                    it.name.contains(keyword, ignoreCase = true)
            } ?: return null
            return files.firstOrNull { it.name.contains("int8", ignoreCase = true) }?.absolutePath
                ?: files.firstOrNull()?.absolutePath
        }
    }
}
