package com.kafkasl.phonewhisper

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import java.io.File

/** How much each version downloaded and how much room it takes, measured on this phone. */
object Sizes {
    private const val PREFS = "sizes"

    data class Used(val app: Long, val yours: Long) { val all get() = app + yours }

    /** Not on the main thread: Android adds up files to answer. */
    fun used(ctx: Context): Used? = try {
        val stats = ctx.getSystemService(StorageStatsManager::class.java)
            .queryStatsForPackage(StorageManager.UUID_DEFAULT, ctx.packageName, Process.myUserHandle())
        Used(stats.appBytes, stats.dataBytes)
    } catch (_: Exception) {
        null
    }

    fun downloaded(ctx: Context, version: Int, bytes: Long) = prefs(ctx).edit().putLong("got_$version", bytes).apply()

    /** Writes down what the version in use takes up. Not on the main thread. */
    fun note(ctx: Context): Used? {
        val now = used(ctx) ?: return null
        prefs(ctx).edit().putLong("used_${BuildConfig.VERSION_CODE}", now.all).apply()
        return now
    }

    fun apk(ctx: Context) = File(ctx.applicationInfo.sourceDir).length()

    /** What to say under a version, or nothing when it was never measured here. [published] is the full download's size. */
    fun words(ctx: Context, version: Int, published: String): String {
        val got = prefs(ctx).getLong("got_$version", 0)
        val used = prefs(ctx).getLong("used_$version", 0)
        val full = if (version == BuildConfig.VERSION_CODE) mb(apk(ctx)) else published
        return listOfNotNull(
            if (got > 0) "Download: ${mb(got)}" else if (full.isNotEmpty()) "Full download: $full" else null,
            if (used > 0) "Storage used: ${mb(used)}" else null).joinToString("  \u00B7  ")
    }

    fun mb(bytes: Long) = when {
        bytes >= 99_500_000 -> "%,d MB".format(Math.round(bytes / 1e6))
        else -> "%.1f MB".format(bytes / 1e6)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
