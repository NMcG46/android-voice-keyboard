package com.kafkasl.phonewhisper

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
    private const val KEY_SEEN_VERSION = "seen_version"
    private const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L
    const val ACTION_STATUS = "com.kafkasl.phonewhisper.UPDATE_STATUS"

    data class Release(val versionCode: Int, val apkUrl: String, val sha256: String)

    private val busy = AtomicBoolean(false)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Set when Android wants a tap before installing; opened from the settings screen. */
    @Volatile var confirmIntent: Intent? = null
    @Volatile var status: String = ""
    @Volatile var onStatus: (() -> Unit)? = null

    internal fun parseRelease(json: String): Release? = try {
        val obj = JSONObject(json)
        Release(obj.getInt("versionCode"), obj.getString("apkUrl"), obj.getString("sha256"))
            .takeIf { it.apkUrl.startsWith("https://") }
    } catch (_: Exception) {
        null
    }

    private fun apkFile(ctx: Context, code: Int) = File(ctx.cacheDir, "update-$code.apk")

    private fun readyApk(ctx: Context): File? = ctx.cacheDir.listFiles()
        ?.filter { it.name.matches(Regex("update-\\d+\\.apk")) }
        ?.filter { it.name.removePrefix("update-").removeSuffix(".apk").toInt() > BuildConfig.VERSION_CODE }
        ?.maxByOrNull { it.name.removePrefix("update-").removeSuffix(".apk").toInt() }

    fun hasDownloaded(ctx: Context) = readyApk(ctx) != null

    fun checkIfDue(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(KEY_LAST_CHECK, 0L) >= CHECK_EVERY_MS) check(ctx)
    }

    /** Looks for a newer release and downloads it. [done] gets true when an update is ready. */
    fun check(ctx: Context, done: (Boolean) -> Unit = {}) {
        if (!busy.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        thread(name = "updater") {
            var ready = false
            try {
                setStatus("Checking for updates...")
                val release = client.newCall(Request.Builder().url(BuildConfig.UPDATE_URL).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    parseRelease(r.body?.string().orEmpty()) ?: throw IOException("unreadable update information")
                }
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                if (release.versionCode > BuildConfig.VERSION_CODE) {
                    download(app, release)
                    ready = true
                    setStatus("Version 1.${release.versionCode} is ready. It installs when your screen turns off, or tap to install now.")
                } else {
                    clearOld(app)
                    setStatus("Up to date")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                setStatus("Couldn't check for updates: ${e.message}")
            } finally {
                busy.set(false)
            }
            done(ready)
        }
    }

    private fun download(ctx: Context, release: Release) {
        val target = apkFile(ctx, release.versionCode)
        if (target.exists()) return
        clearOld(ctx)
        val part = File(ctx.cacheDir, "update.part")
        client.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body ?: throw IOException("Empty download")
            part.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        if (!sha256(part).equals(release.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("The download was damaged")
        }
        if (!part.renameTo(target)) throw IOException("Could not save the update")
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

    /** True once after each successful update, so the app can say that it happened. */
    fun justUpdated(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val before = prefs.getInt(KEY_SEEN_VERSION, BuildConfig.VERSION_CODE)
        prefs.edit().putInt(KEY_SEEN_VERSION, BuildConfig.VERSION_CODE).apply()
        return before < BuildConfig.VERSION_CODE
    }

    private fun clearOld(ctx: Context) {
        ctx.cacheDir.listFiles()?.filter { it.name.startsWith("update") }?.forEach { it.delete() }
    }

    /** Hands the downloaded APK to Android. The app restarts when the install succeeds. */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val apk = readyApk(app) ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            setStatus("Allow installs from this app to finish updating")
            return
        }
        thread(name = "update-install") {
            try {
                val installer = app.packageManager.packageInstaller
                installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("app.apk", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val intent = Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    session.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Install failed", e)
                setStatus("Update failed: ${e.message}")
            }
        }
    }

    internal fun setStatus(text: String) {
        status = text
        onStatus?.invoke()
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                Updater.confirmIntent = intent.getParcelableExtra(Intent.EXTRA_INTENT)
                Updater.setStatus("Tap to install the update")
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.setStatus("Updated")
            else -> Updater.setStatus(
                "Update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"}"
            )
        }
    }
}
