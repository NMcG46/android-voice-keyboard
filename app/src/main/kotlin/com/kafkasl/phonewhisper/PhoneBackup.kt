package com.kafkasl.phonewhisper

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Speech to text on the phone itself. It is how the app works from the start, and with a Google key it steps in when
 * Google can't be used, such as at the free limit or with no internet. It needs a one-time download.
 */
object PhoneBackup {
    /** Small, quick and good at English. */
    val MODEL = MODEL_CATALOG.first { it.recommended }
    /** What versions before 1.26 downloaded. It gets more words wrong. */
    private val OLD_MODEL = MODEL_CATALOG.first { it.archive.startsWith("sherpa-onnx-moonshine-base") }
    const val EXTRA_OFFER = "offer_backup"
    private const val REST_MS = 10 * 60 * 1000L

    /** "" when nothing is happening, otherwise progress or a problem to show. */
    @Volatile var status = ""
        private set
    @Volatile var downloading = false
        private set
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile private var restUntil = 0L

    private val waiting = mutableListOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var tries = 0
    private var onAnyNetwork = false

    /** Runs [then] on the main thread as soon as the phone can write words itself. The result takes it off the list again. */
    fun whenReady(ctx: Context, then: () -> Unit): () -> Unit {
        synchronized(waiting) { if (isReady(ctx)) main.post(then) else waiting += then }
        return { main.removeCallbacks(then); synchronized(waiting) { waiting -= then } }
    }

    internal fun tellEveryone() = synchronized(waiting) { waiting.toList().also { waiting.clear() } }.forEach { main.post(it) }

    /** True on a network where 100 MB costs nothing. Replaced in tests, so they never download. */
    internal var isFree: (Context) -> Boolean = { ctx -> ctx.getSystemService(ConnectivityManager::class.java).let {
        try { it.activeNetwork != null && !it.isActiveNetworkMetered } catch (_: SecurityException) { false }
    } }

    /**
     * Gets the speech model by itself when it is needed and Wi-Fi is there. Never on mobile data, where the person is
     * told the size and decides. Call it whenever the app comes to the front.
     */
    fun keepReady(ctx: Context) {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        val needed = AppPrefs.isOnPhone(prefs) && !isReady(ctx)
        val outdated = ModelDownloader.isInstalled(ctx, OLD_MODEL) && !ModelDownloader.isInstalled(ctx, MODEL)
        if (!downloading && (needed || outdated) && isFree(ctx)) download(ctx, asked = false)
    }

    fun isReady(ctx: Context) = LocalTranscriber.availableModels(ctx).isNotEmpty()

    /** After a limit, use the phone for a while instead of failing against Google each time. */
    fun googleHitLimit() { restUntil = SystemClock.elapsedRealtime() + REST_MS }

    fun shouldUseNow(ctx: Context) = SystemClock.elapsedRealtime() < restUntil && isReady(ctx)

    /** Said when there is nothing on the phone yet that could write words. */
    val NOT_YET = Problem.Explained("The speech download isn't done yet.", Problem.Fix.BACKUP, "Download needed")

    /** With a download on its way, a recording can wait for it. */
    fun canStart(ctx: Context) = isReady(ctx) || downloading || BuiltInSpeech.isThere(ctx)

    /** Live words from this phone, or null when it can only record for now. On the main thread. */
    fun listen(ctx: Context, language: String?, listener: StreamListener): LiveStreamSession? =
        if (isReady(ctx)) startLive(ctx, listener) else BuiltInSpeech.start(ctx, language ?: java.util.Locale.getDefault().toLanguageTag(), listener)

    /** Replaced in tests. */
    internal var startLive: (Context, StreamListener) -> LiveStreamSession = OnPhoneLive::start

    /** Reads a whole recording, or gives null when there is no working speech model. Slow. */
    fun transcribe(ctx: Context, samples: FloatArray): String? = readAll(ctx, samples)

    /** Replaced in tests. */
    internal var readAll: (Context, FloatArray) -> String? = { ctx, samples -> load(ctx)?.transcribe(samples) }

    /** Loads the chosen model, or the first one there is. Slow, so never on the main thread. */
    @Synchronized fun load(ctx: Context): LocalTranscriber? {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        val installed = LocalTranscriber.availableModels(ctx)
        val chosen = prefs.getString(AppPrefs.KEY_LOCAL_MODEL, "").orEmpty().takeIf { it in installed } ?: installed.firstOrNull()
        if (chosen != null && chosen == currentName) return current?.also { it.prepare() }
        current?.release()
        current = chosen?.let { LocalTranscriber.create(ctx, it) }
        currentName = chosen.takeIf { current != null }
        return current
    }

    /** One model for the bubble and the keyboard together. */
    private var current: LocalTranscriber? = null
    private var currentName: String? = null

    /** With [asked] the person chose to, so mobile data is fine too. */
    fun download(ctx: Context, asked: Boolean = true) {
        onAnyNetwork = asked
        if (downloading) return
        downloading = true
        val app = ctx.applicationContext
        tries = 0
        set("Starting the download...")
        get(app)
    }

    /** Pauses before each new try after the connection drops. */
    internal var waits = listOf(2_000L, 10_000L, 30_000L)

    /** Frees the space of the earlier model, once the better one is in its place. */
    private fun replaceOld(app: Context) {
        if (!ModelDownloader.isInstalled(app, OLD_MODEL)) return
        val prefs = app.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(AppPrefs.KEY_LOCAL_MODEL, "") == OLD_MODEL.archive) prefs.edit().remove(AppPrefs.KEY_LOCAL_MODEL).apply()
        ModelDownloader.delete(app, OLD_MODEL)
    }

    private fun get(app: Context) {
        ModelDownloader.download(app, MODEL) { state ->
            when (state) {
                is DownloadState.Downloading -> set("Downloading: ${(state.progress * 100).toInt()}%")
                is DownloadState.Extracting -> set("Almost ready. Unpacking...")
                is DownloadState.Done -> {
                    tries = 0
                    replaceOld(app)
                    downloading = false
                    set("")
                    tellEveryone()
                }
                is DownloadState.Error -> {
                    Diag.log(app, "speech download failed: ${state.message}")
                    if (tries < waits.size) {
                        // The connection often comes right back, and the download goes on where it stopped.
                        main.postDelayed({
                            if (onAnyNetwork || isFree(app)) get(app) else {
                                downloading = false
                                set("The download goes on when you're back on Wi-Fi.")
                            }
                        }, waits[tries++])
                        return@download
                    }
                    downloading = false
                    set("The download stopped. Check your internet and free space, then tap to try again.")
                }
            }
        }
    }

    private fun set(text: String) {
        if (text == status) return
        status = text
        onChange?.invoke()
    }
}
