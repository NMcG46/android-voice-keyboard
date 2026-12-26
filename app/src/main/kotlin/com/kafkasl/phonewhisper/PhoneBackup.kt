package com.kafkasl.phonewhisper

import android.content.Context
import android.os.SystemClock

/**
 * On-phone speech that steps in when Google can't be used, such as at the free limit or with no internet.
 * It needs a one-time download and works without live words.
 */
object PhoneBackup {
    /** Small, quick and good at English. */
    val MODEL = MODEL_CATALOG.first { it.archive.startsWith("sherpa-onnx-moonshine-base") }
    const val EXTRA_OFFER = "offer_backup"
    private const val REST_MS = 10 * 60 * 1000L

    /** "" when nothing is happening, otherwise progress or a problem to show. */
    @Volatile var status = ""
        private set
    @Volatile var downloading = false
        private set
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile private var restUntil = 0L

    fun isReady(ctx: Context) = LocalTranscriber.availableModels(ctx).isNotEmpty()

    /** After a limit, use the phone for a while instead of failing against Google each time. */
    fun googleHitLimit() { restUntil = SystemClock.elapsedRealtime() + REST_MS }

    fun shouldUseNow(ctx: Context) = SystemClock.elapsedRealtime() < restUntil && isReady(ctx)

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

    fun download(ctx: Context) {
        if (downloading) return
        downloading = true
        val app = ctx.applicationContext
        set("Starting the download...")
        ModelDownloader.download(app, MODEL) { state ->
            when (state) {
                is DownloadState.Downloading -> set("Downloading: ${(state.progress * 100).toInt()}%")
                is DownloadState.Extracting -> set("Unpacking. This takes a minute or two.")
                is DownloadState.Done -> { downloading = false; set("") }
                is DownloadState.Error -> {
                    downloading = false
                    Diag.log(app, "backup download failed: ${state.message}")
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
