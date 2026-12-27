// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.memory

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings.Secure
import helium314.keyboard.latin.details.MyDetails
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.DictionaryInfoUtils
import helium314.keyboard.latin.utils.KeptFile
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.PersonalDictionaryTransfer
import helium314.keyboard.settings.preferences.BackupCategory
import helium314.keyboard.settings.preferences.backupFilePatterns
import helium314.keyboard.settings.preferences.getCategoryForFilePath
import helium314.keyboard.settings.preferences.neverRestoredKeys
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * What the app learned and how it is set up, for Android's own backup. Files that Android can put back as they are
 * go along unchanged. Everything else is written to a folder first, without what must not leave the phone, and taken
 * apart again after a restore. Android may call this without starting the app, so nothing here relies on it running.
 */
object MemoryBackup {
    private const val FOLDER = "memory_backup"
    private const val KEYBOARD = "keyboard"
    private const val KEYBOARD_LOCKED = "keyboard_locked"
    private const val FLOATING = "floating_keyboard"
    private const val DETAILS = "my_details.json"
    /** Android stops backing up an app above 25 MB, so pictures are left out before the total gets there. */
    const val MOST_BYTES = 20_000_000L

    private val leftOut = setOf(BackupCategory.CLIPBOARD, BackupCategory.API_KEYS)
    private val learnedFiles = setOf("session_word_boost.dat", "gesture_word_bias.dat")

    /** Where the personal dictionary waits after a restore. Android only lets the keyboard in use write to it. */
    private fun waitingWords(context: Context) = File(context.filesDir, "words_to_bring_back.txt")
    private fun folder(context: Context) = File(context.filesDir, FOLDER)

    private fun ownPrefs(context: Context) = mapOf(
        KEYBOARD to DeviceProtectedUtils.getSharedPreferences(context),
        KEYBOARD_LOCKED to context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE),
        FLOATING to DeviceProtectedUtils.getSharedPreferences(context, "floating_keyboard_prefs"),
    )

    /** Secrets by any name, and what only fits the phone it was found on. */
    fun mayLeave(key: String) = key !in neverRestoredKeys && key !in setOf("keypress_sound_way", "emoji_max_sdk", "pinned_clips",
        Settings.PREF_TRANSLATE_ALLOWED) // it asks again on a new phone
        && !key.startsWith("pref_extracted_asset") && key != "pref_gesture_lib_just_installed" // about files that are not in the backup
        && listOf("api_key", "apikey", "secret", "password").none { it in key.lowercase() } && !key.lowercase().endsWith("token")

    /** A web address with a login or a key inside it. */
    private val login = Regex("(?i)^\\s*[a-z]+://([^/]*@|\\S*\\?\\S*=)\\S*\\s*$")
    internal fun mayHoldLogin(value: String) = login.matches(value)

    /**
     * Hands every file that belongs in the backup to [send]. [more] are settings kept outside the keyboard, and [skip]
     * says which of them stay here.
     */
    fun send(context: Context, more: Map<String, SharedPreferences>, skip: (String) -> Boolean, send: (File) -> Unit) {
        val folder = folder(context)
        folder.deleteRecursively()
        folder.mkdirs()
        try {
            for ((name, prefs) in ownPrefs(context)) File(folder, "$name.json").writeText(toJson(prefs.all.filterKeys(::mayLeave)))
            for ((name, prefs) in more) File(folder, "$name.json").writeText(toJson(prefs.all.filterKeys { mayLeave(it) && !skip(it) }))
            KeptFile.read(MyDetails.fileOf(context)) { it }?.let { File(folder, DETAILS).writeText(it) }
            addPersonalWords(context)
            var room = MOST_BYTES
            for (file in folder.listFiles().orEmpty().toList() + learned(context)) {
                if (file.length() > room) {
                    Log.w("MemoryBackup", "no room for ${file.name}")
                    continue
                }
                room -= file.length()
                send(file)
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    /** Learned words first and pictures last, in case there is no room for all. */
    internal fun learned(context: Context): List<File> =
        listOf(context.filesDir, DeviceProtectedUtils.getFilesDir(context)).distinctBy { it.path }.flatMap { dir ->
            dir.walk().onEnter { it.name != FOLDER && it.name != "models" }.filter { it.isFile }.mapNotNull { file ->
                val path = file.relativeTo(dir).path
                val category = getCategoryForFilePath(path)
                when {
                    path in learnedFiles -> file to 0
                    backupFilePatterns.none { path.matches(it) } || category in leftOut -> null
                    file.name == DictionaryInfoUtils.MAIN_DICT_FILE_NAME -> null // comes with the app, and is big
                    category == BackupCategory.TYPING_HISTORY -> file to 0
                    else -> file to 1
                }
            }
        }.sortedWith(compareBy({ it.second }, { it.first.length() })).map { it.first }

    /**
     * Adds the personal dictionary as a file. While another keyboard is in use it can't be read, and an empty answer would
     * wipe the words from the backup, so the last copy goes along then.
     */
    private fun addPersonalWords(context: Context) {
        val file = waitingWords(context)
        val inUse = Secure.getString(context.contentResolver, Secure.DEFAULT_INPUT_METHOD).orEmpty()
            .startsWith("${context.packageName}/")
        val copy = File(context.filesDir, "personal_words_copy.txt")
        if (!file.exists() && inUse) {
            val words = try { PersonalDictionaryTransfer.readAll(context) } catch (e: Exception) { // of a phone without one, or locked away
                Log.w("MemoryBackup", "can't read the personal dictionary", e)
                null
            }
            if (words != null) copy.bufferedWriter().use { PersonalDictionaryTransfer.write(words.asSequence(), it) }
        }
        val last = if (file.exists()) file else copy
        if (last.exists()) last.copyTo(File(folder(context), waitingWords(context).name))
    }

    /** Puts back what [send] had to change, once Android has restored the files. */
    fun bringBack(context: Context, more: Map<String, SharedPreferences>): Boolean {
        val folder = folder(context)
        if (!folder.exists()) return false
        try {
            var any = false
            for ((name, prefs) in ownPrefs(context) + more) {
                val file = File(folder, "$name.json")
                if (!file.exists()) continue
                try {
                    putAll(prefs, file.readText())
                    any = true
                } catch (e: org.json.JSONException) {
                    Log.w("MemoryBackup", "can't read $name", e) // the rest is still worth having
                }
            }
            File(folder, DETAILS).takeIf { it.exists() }?.let { KeptFile.write(MyDetails.fileOf(context), it.readText()) }
            val words = File(folder, waitingWords(context).name)
            if (words.exists()) words.copyTo(waitingWords(context), overwrite = true)
            return any
        } finally {
            folder.deleteRecursively()
        }
    }

    /** Adds restored words to the personal dictionary. Only works while the keyboard is in use, and not on the main thread. */
    fun addWaitingWords(context: Context) {
        val file = waitingWords(context)
        if (!file.exists()) return
        try {
            val words = file.bufferedReader().use { PersonalDictionaryTransfer.parse(it) }
            PersonalDictionaryTransfer.insert(context, words, skipExisting = true)
            // refused without an error when the keyboard isn't in use yet: try again next time
            if (words.isEmpty() || PersonalDictionaryTransfer.readAll(context).isNotEmpty()) file.delete()
        } catch (e: IOException) {
            Log.w("MemoryBackup", "can't read the restored words", e)
        } catch (e: RuntimeException) {
            Log.w("MemoryBackup", "can't add the restored words", e)
        }
    }

    internal fun toJson(settings: Map<String, *>): String {
        val all = JSONObject()
        for ((key, value) in settings) {
            if (value is String && mayHoldLogin(value)) continue
            val (type, plain) = when (value) {
                is Boolean -> "boolean" to value
                is Int -> "int" to value
                is Long -> "long" to value
                is Float -> "float" to value.toString()
                is String -> "string" to value
                is Set<*> -> "set" to JSONArray(value)
                else -> continue
            }
            all.put(key, JSONObject().put("type", type).put("value", plain))
        }
        return all.toString()
    }

    internal fun putAll(prefs: SharedPreferences, json: String) {
        val all = JSONObject(json)
        val edit = prefs.edit()
        for (key in all.keys()) {
            if (!mayLeave(key)) continue
            val one = all.getJSONObject(key)
            when (one.getString("type")) {
                "boolean" -> edit.putBoolean(key, one.getBoolean("value"))
                "int" -> edit.putInt(key, one.getInt("value"))
                "long" -> edit.putLong(key, one.getLong("value"))
                "float" -> edit.putFloat(key, one.getString("value").toFloat())
                "string" -> edit.putString(key, one.getString("value"))
                "set" -> edit.putStringSet(key, one.getJSONArray("value").let { a -> (0..<a.length()).mapTo(mutableSetOf()) { a.getString(it) } })
            }
        }
        edit.commit() // Android ends the app right after a restore
    }
}
