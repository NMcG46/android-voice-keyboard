package com.kafkasl.phonewhisper

import android.app.Activity
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Self-update from this repository's `updates` branch, which `scripts/publish-update.sh` fills.
 *
 * `latest.json` names the newest version, its APK and the APK's checksum. Android only accepts an
 * update signed with the same key as the installed app, so a tampered download cannot replace it.
 */
object Updater {
    private const val TAG = "Updater"
    private const val PREFS = "updater"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_TRIED = "tried"
    private const val KEY_TRIED_AT = "tried_at"
    /** The file is tiny, and this only runs while the phone is awake. */
    private const val CHECK_EVERY_MS = 15 * 60 * 1000L
    /** Waking the mobile network costs far more battery than the check itself. */
    private const val CHECK_ON_MOBILE_DATA_MS = 60 * 60 * 1000L
    private const val TRY_AGAIN_MS = 6 * 60 * 60 * 1000L
    private const val KEY_NOTIFIED = "notified_version"
    private const val INSTALL_TIMEOUT_MS = 90_000L
    private const val CHANNEL = "updates_quiet"
    private const val NOTIFICATION = 1
    const val EXTRA_INSTALL = "install_update"
    const val ACTION_STATUS = "com.kafkasl.phonewhisper.UPDATE_STATUS"

    /** [patchUrl] leads to only what changed since [patchFrom], which is a small part of the whole app. */
    data class Release(val versionCode: Int, val apkUrl: String, val sha256: String, val patchFrom: Int = 0, val patchUrl: String = "",
        /** The list of code that Android should prepare during the install, so the new version is fast at once. */
        val profileUrl: String = "")

    @Volatile private var busy = false
    private val waiting = mutableListOf<(Boolean) -> Unit>()
    /** Replaced in tests. */
    internal var updateUrl = BuildConfig.UPDATE_URL
    /** The same file without the plain address's five-minute cache. It allows few requests, so it may refuse. */
    internal var freshUrl: String? = freshUrlOf(BuildConfig.UPDATE_URL)

    internal fun freshUrlOf(url: String): String? =
        Regex("https://raw\\.githubusercontent\\.com/([^/]+/[^/]+)/([^/]+)/(.+)").matchEntire(url)?.destructured
            ?.let { (repo, branch, file) -> "https://api.github.com/repos/$repo/contents/$file?ref=$branch" }
    private val client by lazy { Net.client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build() }

    enum class Stage { IDLE, CHECKING, DOWNLOADING, READY, INSTALLING, CONFIRM, FAILED, CURRENT }

    /** [percent] is only meaningful while downloading. [message] says what went wrong in FAILED. */
    data class State(val stage: Stage, val version: Int = 0, val percent: Int = 0, val message: String = "") {
        val versionName get() = "1.$version"
        val text get() = when (stage) {
            Stage.IDLE -> "Updates take care of themselves. Tap to look for one now."
            Stage.CHECKING -> "Looking for something new..."
            Stage.DOWNLOADING -> "Getting version $versionName for you: $percent%"
            Stage.READY -> "Version $versionName is here. It goes in by itself when you leave the app, or tap to get it now."
            Stage.INSTALLING -> "Putting in version $versionName. The app closes for a moment, and then you're all set."
            Stage.CONFIRM -> "Version $versionName is ready. Your phone just wants your OK."
            Stage.FAILED -> message
            Stage.CURRENT -> "You're all set with the newest version"
        }
    }

    @Volatile var state = State(Stage.IDLE)
        private set
    /** Android's own "update this app?" screen, when it wants a tap first. */
    @Volatile var confirmIntent: Intent? = null
    @Volatile var onChange: (() -> Unit)? = null
    /** Hears when an update is downloaded and can go in. */
    @Volatile var onReady: (() -> Unit)? = null
    /** The app screen in view, if any. Android only lets a visible screen open the installer. */
    @Volatile var visibleScreen: Activity? = null
    /** Ignores news about installs that were replaced by a newer attempt. */
    @Volatile private var sessionId = -1

    internal fun parseRelease(json: String): Release? = try {
        val obj = JSONObject(json)
        Release(obj.getInt("versionCode"), obj.getString("apkUrl"), obj.getString("sha256"),
            obj.optInt("patchFrom"), obj.optString("patchUrl").takeIf { it.startsWith("https://") }.orEmpty(),
            obj.optString("profileUrl").takeIf { it.startsWith("https://") }.orEmpty())
            .takeIf { it.apkUrl.startsWith("https://") }
    } catch (_: Exception) {
        null
    }

    private fun profileFile(ctx: Context, code: Int) = File(ctx.cacheDir, "update-$code.dm")
    /** True while an install includes a profile, so a phone that refuses it can go on without. */
    @Volatile private var withProfile = false

    private fun apkFile(ctx: Context, code: Int) = File(ctx.cacheDir, "update-$code.apk")

    private fun readyApk(ctx: Context): File? = ctx.cacheDir.listFiles()
        ?.filter { it.name.matches(Regex("update-\\d+\\.apk")) }
        ?.filter { it.name.removePrefix("update-").removeSuffix(".apk").toInt() > BuildConfig.VERSION_CODE }
        ?.maxByOrNull { it.name.removePrefix("update-").removeSuffix(".apk").toInt() }

    fun checkIfDue(ctx: Context, done: (Boolean) -> Unit = {}) {
        if (untilDue(ctx) <= 0) check(ctx, done)
    }

    /** How long until the next check, or 0 when it is time. */
    fun untilDue(ctx: Context): Long {
        val metered = try { ctx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered } catch (_: SecurityException) { false }
        val every = if (metered) CHECK_ON_MOBILE_DATA_MS else CHECK_EVERY_MS
        val since = System.currentTimeMillis() - ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_CHECK, 0L)
        // A clock that was set back must not stop the checks.
        return if (since < 0) 0 else (every - since).coerceAtLeast(0)
    }

    fun hasUpdate(ctx: Context) = readyApk(ctx) != null

    /** Looks for a newer release and downloads it. [done] gets true when an update is ready. */
    fun check(ctx: Context, done: (Boolean) -> Unit = {}) {
        if (state.stage == Stage.INSTALLING) return
        synchronized(waiting) {
            waiting += done
            // A check is already running, and its answer will do for this caller too.
            if (busy) return
            busy = true
        }
        val app = ctx.applicationContext
        thread(name = "updater") {
            var ready = false
            try {
                if (state.version == 0) set(app, State(Stage.CHECKING))
                val release = newest(app)
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                if (release.versionCode > BuildConfig.VERSION_CODE) {
                    val confirming = confirmIntent != null && state.version == release.versionCode
                    download(app, release)
                    ready = true
                    if (!confirming) {
                        confirmIntent = null
                        set(app, State(Stage.READY, release.versionCode))
                    }
                } else {
                    clearOld(app)
                    set(app, State(Stage.CURRENT))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                // An update that is already downloaded can still be installed without a connection.
                if (readyApk(app) != null && state.version > 0) ready = true
                else set(app, State(Stage.FAILED, state.version, message = checkProblem(e)))
            }
            val callers = synchronized(waiting) { busy = false; waiting.toList().also { waiting.clear() } }
            callers.forEach { it(ready) }
            if (ready) onReady?.invoke()
        }
    }

    private fun newest(ctx: Context): Release {
        freshUrl?.let { url -> runCatching { fetch(ctx, url) }.getOrNull() }?.let { return it }
        return fetch(ctx, updateUrl)
    }

    private fun fetch(ctx: Context, url: String): Release {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github.raw+json")
        val known = prefs.getString("known $url", null)
        // "Only if it changed since." GitHub doesn't count an unchanged answer against its limit.
        if (known != null) prefs.getString("tag $url", null)?.let { request.header("If-None-Match", it) }
        return client.newCall(request.build()).execute().use { r ->
            if (r.code == 304 && known != null) return parseRelease(known) ?: throw IOException("unreadable update information")
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body?.string().orEmpty()
            val release = parseRelease(body) ?: throw IOException("unreadable update information")
            prefs.edit().putString("known $url", body).putString("tag $url", r.header("ETag")).apply()
            release
        }
    }

    internal fun checkProblem(e: Exception): String = when {
        e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException ->
            "Can't look for updates without internet. It tries again by itself."
        "ENOSPC" in e.message.orEmpty() -> "Your phone is full, so the update has no room. Free up a little space and it tries again."
        e is java.io.IOException -> "The update didn't make it this time. It tries again by itself."
        else -> "Couldn't get the update: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun download(ctx: Context, release: Release) {
        val target = apkFile(ctx, release.versionCode)
        if (target.exists()) return
        var bytes = 0L
        fun get(url: String, to: File) { save(ctx, release, url, to); bytes += to.length() }
        fun done() = Sizes.downloaded(ctx, release.versionCode, bytes)
        clearOld(ctx)
        set(ctx, State(Stage.DOWNLOADING, release.versionCode))
        if (Build.VERSION.SDK_INT >= 31 && release.profileUrl.isNotEmpty()) {
            val profile = profileFile(ctx, release.versionCode)
            try { get(release.profileUrl, profile) } catch (_: IOException) { profile.delete() }
        }
        val part = File(ctx.cacheDir, "update.part")
        if (release.patchFrom == BuildConfig.VERSION_CODE && release.patchUrl.isNotEmpty()) try {
            val patch = File(ctx.cacheDir, "update.patch")
            get(release.patchUrl, patch)
            Patch.apply(File(ctx.applicationInfo.sourceDir), patch, part)
            patch.delete()
            if (sha256(part).equals(release.sha256, ignoreCase = true) && part.renameTo(target)) {
                Diag.log(ctx, "update: only the changes were downloaded")
                done()
                return
            }
            Diag.log(ctx, "update: the changes didn't fit, getting all of it")
        } catch (e: Exception) {
            Diag.log(ctx, "update: the changes didn't work, getting all of it: ${e.javaClass.simpleName}")
        }
        get(release.apkUrl, part)
        if (!sha256(part).equals(release.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("the download was damaged")
        }
        if (!part.renameTo(target)) throw IOException("it couldn't be saved")
        done()
    }

    private fun save(ctx: Context, release: Release, url: String, part: File) {
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body ?: throw IOException("Empty download")
            val total = body.contentLength()
            part.outputStream().use { out ->
                val input = body.byteStream()
                val buf = ByteArray(65536)
                var got = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    got += n
                    val percent = if (total > 0) (got * 100 / total).toInt() else 0
                    if (percent != state.percent) set(ctx, State(Stage.DOWNLOADING, release.versionCode, percent), log = false)
                }
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun clearOld(ctx: Context) {
        ctx.cacheDir.listFiles()?.filter { it.name.startsWith("update") }?.forEach { it.delete() }
    }

    /** Called whenever one of the app's screens comes into view. Leaves a failed install's reason on screen. */
    fun onScreenShown(screen: Activity) {
        visibleScreen = screen
        clearNotification(screen)
        if (screen.intent.getBooleanExtra(EXTRA_INSTALL, false)) {
            screen.intent.removeExtra(EXTRA_INSTALL)
            installNow(screen)
        } else if (state.stage != Stage.FAILED || state.version == 0) {
            check(screen)
        }
    }

    /** What the Install button does: open Android's confirmation if one is waiting, else get the newest version and install it. */
    fun installNow(screen: Activity) {
        val confirm = confirmIntent
        when {
            !screen.packageManager.canRequestPackageInstalls() ->
                SetupLinks.open(screen, SetupLinks.allowUpdates(screen))
            confirm != null -> openConfirmation(screen, confirm)
            else -> check(screen) { ready -> if (ready) install(screen) }
        }
    }

    private fun openConfirmation(screen: Activity, confirm: Intent) {
        try {
            // Android draws this one itself, so at least it fades in like the rest of the app.
            screen.startActivity(confirm, ActivityOptions.makeCustomAnimation(screen, R.anim.screen_in, R.anim.screen_still).toBundle())
        } catch (e: Exception) {
            confirmIntent = null
            set(screen, State(Stage.FAILED, state.version, message = "Your phone wouldn't open the installer. Tap to try again."))
        }
    }

    /**
     * Installs a downloaded update with nothing on screen. Android allows that for an app that updates itself.
     * When it refuses, this waits hours before trying the same version again.
     */
    fun installQuietly(ctx: Context) {
        val apk = readyApk(ctx) ?: return
        if (visibleScreen != null || confirmIntent != null || state.stage == Stage.INSTALLING || busy) return
        val version = versionOf(apk)
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (prefs.getInt(KEY_TRIED, 0) == version && now - prefs.getLong(KEY_TRIED_AT, 0L) in 0 until TRY_AGAIN_MS) return
        prefs.edit().putInt(KEY_TRIED, version).putLong(KEY_TRIED_AT, now).commit()
        install(ctx)
    }

    /** Hands the downloaded APK to Android. The app closes when the install succeeds. */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val apk = readyApk(app) ?: return
        val version = versionOf(apk)
        if (!app.packageManager.canRequestPackageInstalls()) {
            set(app, State(Stage.FAILED, version, message = "Your phone needs you to allow updates from this app. Tap to allow."))
            return
        }
        set(app, State(Stage.INSTALLING, version))
        Handler(Looper.getMainLooper()).postDelayed({
            if (state == State(Stage.INSTALLING, version)) {
                set(app, State(Stage.FAILED, version, message = "Your phone hasn't answered about the update. Tap to try again."))
            }
        }, INSTALL_TIMEOUT_MS)
        thread(name = "update-install") {
            try {
                val installer = app.packageManager.packageInstaller
                sessionId = -1
                installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val id = installer.createSession(params)
                sessionId = id
                installer.openSession(id).use { session ->
                    session.openWrite("app.apk", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val profile = profileFile(app, version)
                    withProfile = profile.exists()
                    // Android pairs the two by name.
                    if (withProfile) session.openWrite("app.dm", 0, profile.length()).use { out ->
                        profile.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val intent = Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    session.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Install failed", e)
                set(app, State(Stage.FAILED, version, message = "The update didn't install: ${e.message ?: e.javaClass.simpleName}"))
            }
        }
    }

    /** Android's answer about an install that [install] started. */
    internal fun onInstallResult(ctx: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (id != sessionId) return
        val version = state.version
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            confirmIntent = confirm
            set(ctx, State(Stage.CONFIRM, version))
            val screen = visibleScreen
            if (screen != null) openConfirmation(screen, confirm) else notifyStuck(ctx)
            return
        }
        confirmIntent = null
        if (withProfile && status in listOf(PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_FAILURE_INVALID)) {
            withProfile = false
            profileFile(ctx, version).delete()
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_TRIED).apply()
            Diag.log(ctx, "update: trying again without the profile")
            return install(ctx)
        }
        if (status == PackageInstaller.STATUS_SUCCESS) set(ctx, State(Stage.CURRENT))
        else set(ctx, State(Stage.FAILED, version,
            message = installProblem(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))))
        if (status != PackageInstaller.STATUS_SUCCESS) notifyStuck(ctx)
    }

    internal fun installProblem(status: Int, detail: String?): String = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "No problem, the update can wait. Tap Install whenever you're ready."
        PackageInstaller.STATUS_FAILURE_BLOCKED ->
            "Your phone blocked the update. Samsung's Auto Blocker can do this. It's in Settings, under Security and privacy."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Your phone needs a little more free space for this update."
        PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
        PackageInstaller.STATUS_FAILURE_INVALID -> "Your phone refused the update: ${detail ?: "no reason given"}"
        else -> "The update didn't install: ${detail ?: "no reason given"}"
    }

    private fun versionOf(apk: File) = apk.name.removePrefix("update-").removeSuffix(".apk").toInt()

    /** One silent notice for each version that can't go in by itself. Otherwise updates would stop unnoticed. */
    private fun notifyStuck(ctx: Context) {
        if (visibleScreen != null) return
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_NOTIFIED, 0) == state.version) return
        prefs.edit().putInt(KEY_NOTIFIED, state.version).apply()
        val manager = ctx.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel("updates")
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Updates that need a tap", NotificationManager.IMPORTANCE_LOW))
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_INSTALL, state.stage == Stage.CONFIRM)
        val tap = PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // Android drops this quietly when notifications aren't allowed. The bubble says it instead.
        manager.notify(NOTIFICATION, Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Something new for Hold to Talk").setContentText("One tap puts in version ${state.versionName}.")
            .setContentIntent(tap).setAutoCancel(true).build())
    }

    fun clearNotification(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)

    internal fun set(ctx: Context, new: State, log: Boolean = true) {
        state = new
        onChange?.invoke()
        if (log) Diag.log(ctx, "update: ${new.text}")
    }
}

/** Hears Android's install results, and hears when this app has just been replaced by a newer version. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Diag.log(ctx, "updated to ${BuildConfig.VERSION_NAME}")
            Updater.clearNotification(ctx)
        } else Updater.onInstallResult(ctx.applicationContext, intent)
    }
}
