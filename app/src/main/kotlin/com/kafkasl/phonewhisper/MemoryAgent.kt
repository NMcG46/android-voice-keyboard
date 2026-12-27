package com.kafkasl.phonewhisper

import android.app.KeyguardManager
import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.format.DateUtils
import helium314.keyboard.latin.memory.MemoryBackup
import java.io.File

/**
 * Gives Android what the app learned, for the person's own Google backup or a move to a new phone, and puts it back.
 * Android only calls this while the phone rests on its charger. It goes to the cloud only when the phone's screen lock
 * encrypts it first.
 */
class MemoryAgent : BackupAgent() {
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) {}
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) {}

    override fun onFullBackup(data: FullBackupDataOutput) {
        // Android ends the app after a backup, which must not cost anyone a word.
        Memory.betweenDictations { write(data) }
    }

    private fun write(data: FullBackupDataOutput) {
        val toPhone = data.transportFlags and FLAG_DEVICE_TO_DEVICE_TRANSFER != 0
        val encrypted = data.transportFlags and FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED != 0
        val prefs = Memory.prefs(this)
        when (Memory.plan(toPhone, encrypted, Memory.isOn(prefs))) {
            Memory.Plan.NOTHING -> return
            // Something has to go, or the old copy would stay in the cloud.
            Memory.Plan.EMPTY -> File(filesDir, "backup_is_off").let {
                it.writeText("off")
                fullBackupFile(it, data)
                it.delete()
            }
            Memory.Plan.ALL -> {
                MemoryBackup.send(this, mapOf(Memory.NAME to prefs), Memory::staysHere) { fullBackupFile(it, data) }
                if (!toPhone) prefs.edit().putLong(Memory.KEY_SENT, System.currentTimeMillis()).commit()
            }
        }
    }

    override fun onRestoreFinished() {
        File(filesDir, "backup_is_off").delete()
        val prefs = Memory.prefs(this)
        if (MemoryBackup.bringBack(this, mapOf(Memory.NAME to prefs))) prefs.edit().putLong(Memory.KEY_BACK, System.currentTimeMillis()).commit()
    }
}

/** The backup of what the app learned: whether it's on, what stays out, and how it's going. */
object Memory {
    const val NAME = "hold_to_talk"
    const val KEY_ON = "memory_backup"
    const val KEY_SENT = "memory_backup_sent"
    const val KEY_BACK = "memory_backup_back"

    /** Android gives up on a backup after 5 minutes. The last of them is for the words of a dictation that is still going. */
    private const val STOP_TALKING_MS = 3 * 60_000L + 45_000
    private const val LONGEST_WAIT_MS = 4 * 60_000L + 45_000

    /** Someone is dictating, words are still on their way, or an update is going in. */
    fun isBusy() = WhisperAccessibilityService.instance?.isDictating == true || MicKeyDictation.running != null ||
        Repair.isWorking() || Updater.state.stage == Updater.Stage.INSTALLING

    /**
     * Holds up the thread Android backs up on, never the main one, until nobody needs the app. A dictation that goes on for
     * too long is ended as if its time was up, because Android would otherwise close the app in the middle of it.
     * [began] is when Android asked for the backup.
     */
    internal fun letWordsLand(began: Long, busy: () -> Boolean = ::isBusy, stopTalking: () -> Unit = ::stopTalking,
        stopAfter: Long = STOP_TALKING_MS, longest: Long = LONGEST_WAIT_MS, step: Long = 500) {
        fun passed() = SystemClock.elapsedRealtime() - began
        var stopped = false
        var quiet = !busy()
        while (!quiet && passed() < longest) {
            if (!stopped && passed() >= stopAfter) {
                stopped = true
                stopTalking()
            }
            Thread.sleep(step)
            // the words go into the box just after a dictation counts as over
            quiet = !busy() && run { Thread.sleep(step); !busy() }
        }
    }

    /** Waits before [work], and again after it for anyone who started talking meanwhile. Both fit in the time Android gives. */
    internal fun betweenDictations(busy: () -> Boolean = ::isBusy, step: Long = 500, work: () -> Unit) {
        val began = SystemClock.elapsedRealtime()
        letWordsLand(began, busy, step = step)
        try {
            work()
        } finally {
            letWordsLand(began, busy, step = step)
        }
    }

    private fun stopTalking() {
        Handler(Looper.getMainLooper()).post {
            WhisperAccessibilityService.instance?.finishDictation()
            MicKeyDictation.running?.stop()
        }
    }

    enum class Plan { NOTHING, EMPTY, ALL }

    /** Without encryption nothing is sent, so a good copy from before is kept. */
    fun plan(toPhone: Boolean, encrypted: Boolean, on: Boolean) = when {
        toPhone -> Plan.ALL
        !on -> Plan.EMPTY
        encrypted -> Plan.ALL
        else -> Plan.NOTHING
    }

    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    fun isOn(prefs: SharedPreferences) = prefs.getBoolean(KEY_ON, true)

    /** A new phone needs its own setup, speech download and places on the screen. */
    fun staysHere(key: String) = key in setOf(SetupActivity.KEY_DONE, MainActivity.KEY_LAST_VERSION, AppPrefs.KEY_LOCAL_MODEL, KEY_SENT, KEY_BACK) ||
        key.startsWith("overlay_")

    fun status(ctx: Context): String {
        val prefs = prefs(ctx)
        val sent = prefs.getLong(KEY_SENT, 0)
        val back = prefs.getLong(KEY_BACK, 0)
        fun day(at: Long) = DateUtils.formatDateTime(ctx, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
        return when {
            !isOn(prefs) -> "Off. If this phone is lost, the app starts over. The copy in your Google account is emptied at the next backup."
            !ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure -> "Waiting. Set a screen lock on your phone first, because it's what encrypts the backup."
            sent > 0 -> "Last sent ${day(sent)}"
            back > 0 -> "Brought back ${day(back)}. The next backup runs while your phone charges on Wi-Fi."
            else -> "Not sent yet. It runs by itself while your phone charges on Wi-Fi, if Google backup is on."
        }
    }
}
