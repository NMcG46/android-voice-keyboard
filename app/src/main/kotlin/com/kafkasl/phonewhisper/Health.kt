package com.kafkasl.phonewhisper

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Whether dictation can work right now, from real checks. The strip at the top of the app shows it. */
object Health {
    enum class Fix { NONE, MICROPHONE, BUBBLE, KEY, MODEL, UPDATE, CHECK }

    /** [good] is null while something is still being checked. */
    data class Now(val good: Boolean?, val title: String, val detail: String, val fix: Fix = Fix.NONE)

    /** What Google said about the key: null before the first answer, "" when it was accepted. */
    @Volatile private var answer: String? = null
    /** Null while asking, "" when Google accepts the key, or else what is wrong. */
    val keyProblem: String? get() = answer

    private var checkedKey = ""
    private var checkedAt = 0L
    private var asking = false

    fun now(ctx: Context): Now {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        val onPhone = AppPrefs.isOnPhone(prefs)
        val version = "version ${BuildConfig.VERSION_NAME}"
        val update = Updater.state
        val said = answer
        return when {
            !SelfCheck.micAllowed(ctx) -> Now(false, "The microphone is off", "Tap to fix", Fix.MICROPHONE)
            WhisperAccessibilityService.instance == null -> Now(false, "The bubble is off", "Suggestions can't see your chats. Tap to fix", Fix.BUBBLE)
            onPhone && !PhoneBackup.isReady(ctx) -> if (PhoneBackup.downloading) Now(null, "Getting ready to listen", PhoneBackup.status)
                else Now(false, "One download left", "Tap to get speech for your phone, ${PhoneBackup.MODEL.sizeMb} MB", Fix.MODEL)
            !onPhone && !said.isNullOrEmpty() -> when {
                !said.startsWith(OFFLINE) -> Now(false, "Google has a problem with your key", said, if ("key" in said) Fix.KEY else Fix.CHECK)
                PhoneBackup.isReady(ctx) -> Now(true, "Working without internet", "Your phone writes your words itself")
                else -> Now(false, "No connection to Google", "Check your internet. Tap to try again.", Fix.CHECK)
            }
            update.stage == Updater.Stage.CONFIRM -> Now(false, "Version ${update.versionName} is ready", "Your phone wants a tap. Tap here.", Fix.UPDATE)
            !ctx.packageManager.canRequestPackageInstalls() -> Now(false, "Updates are off", "Tap to turn them on", Fix.UPDATE)
            update.stage == Updater.Stage.FAILED -> Now(true, "Working", if (update.version == 0) "V${version.drop(1)}. Couldn't check for updates." else "The update didn't finish. Tap to try again.", Fix.UPDATE)
            update.stage == Updater.Stage.DOWNLOADING || update.stage == Updater.Stage.INSTALLING || update.stage == Updater.Stage.READY ->
                Now(true, "Working", when (update.stage) {
                    Updater.Stage.DOWNLOADING -> "Getting ${update.versionName}: ${update.percent}%"
                    Updater.Stage.READY -> "${update.versionName} installs when you leave"
                    else -> "Installing ${update.versionName}"
                }, Fix.UPDATE)
            !onPhone && said == null || update.stage == Updater.Stage.CHECKING || update.stage == Updater.Stage.IDLE -> Now(null, "Checking...", "V" + version.drop(1))
            else -> Now(true, "Working", "Up to date, $version")
        }
    }

    /** Asks Google whether the key still works, at most every ten minutes. It costs nothing: it only lists the models. */
    fun check(ctx: Context, again: Boolean = false, done: () -> Unit) {
        val prefs = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        val key = AppPrefs.geminiApiKey(prefs)
        if (AppPrefs.isElevenLabs(prefs)) { answer = ""; return done() }
        if (key != checkedKey || again) answer = null
        val old = answer == null || answer != "" || SystemClock.elapsedRealtime() - checkedAt > KEEP_MS
        if (key.isBlank() || asking || !old) return
        asking = true
        checkedKey = key
        ask(key) { problem ->
            Handler(Looper.getMainLooper()).post {
                asking = false
                checkedAt = SystemClock.elapsedRealtime()
                answer = problem.orEmpty()
                done()
            }
        }
    }

    /** Replaced in tests. */
    internal var ask: (String, (String?) -> Unit) -> Unit = GeminiKey::check
    internal const val OFFLINE = "Couldn't reach Google"
    private const val KEEP_MS = 10 * 60 * 1000L
}
