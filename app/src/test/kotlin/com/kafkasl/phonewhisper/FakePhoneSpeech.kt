package com.kafkasl.phonewhisper

import android.content.Context
import java.io.File
import kotlin.math.abs

/**
 * Stands in for the speech model, which can't run here. Each word is under a third of a second of sound whose
 * length says which word it is, so text can be compared with exactly what was "said".
 */
object FakePhoneSpeech {
    private const val WORD = 4800
    private const val SHORTEST = 1700
    private const val LONGER = 4
    private val real = PhoneBackup.startLive
    private val realReadAll = PhoneBackup.readAll

    fun word(n: Int): ByteArray = ByteArray(WORD * 2).also {
        for (i in 0 until WORD) {
            val s = if (i < SHORTEST + n * LONGER) 8000 else 0
            it[i * 2] = s.toByte(); it[i * 2 + 1] = (s shr 8).toByte()
        }
    }

    /** Reads back the words in the sound. A word that was cut in two gives "broken". */
    val reader = OnPhoneLive.Reader { samples ->
        val words = mutableListOf<String>()
        var i = 0
        while (i < samples.size) {
            if (abs(samples[i]) < 0.0005f) { i++; continue }
            val began = i
            while (i < samples.size && abs(samples[i]) >= 0.0005f) i++
            // The newest word is often only half said when the live words are read.
            if (i == samples.size) break
            val extra = i - began - SHORTEST
            words += if (extra >= 0 && extra % LONGER == 0) "word${extra / LONGER}" else "broken"
        }
        words.joinToString(" ")
    }

    fun install(ctx: Context, load: () -> OnPhoneLive.Reader? = { reader }) {
        File(ctx.filesDir, "models/${PhoneBackup.MODEL.archive}").mkdirs()
        PhoneBackup.startLive = { _, listener -> OnPhoneLive(load, listener) }
        PhoneBackup.readAll = { _, samples -> load()?.read(samples) }
    }

    /** Pretends the download is running. */
    fun downloading(on: Boolean) =
        PhoneBackup::class.java.getDeclaredField("downloading").apply { isAccessible = true }.setBoolean(PhoneBackup, on)

    /** Tells everyone who waits that the model is there. */
    fun arrived() = PhoneBackup.tellEveryone()

    fun remove(ctx: Context) {
        PhoneBackup.startLive = real
        PhoneBackup.readAll = realReadAll
        File(ctx.filesDir, "models").deleteRecursively()
    }
}
