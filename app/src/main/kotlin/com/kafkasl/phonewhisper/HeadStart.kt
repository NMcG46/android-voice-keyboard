package com.kafkasl.phonewhisper

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import helium314.keyboard.latin.memory.ChatLesson
import helium314.keyboard.latin.memory.OldChats
import helium314.keyboard.latin.memory.WordCounts
import kotlin.concurrent.thread

/**
 * Teaches the keyboard from what someone wrote before they had it: files that chat apps and other keyboards hand out.
 * The files are read here on the phone, only the person's own messages count, and nothing but words is kept.
 * Create it together with the [screen], as Android requires for picking files.
 */
class HeadStart(private val screen: AppCompatActivity, private val changed: () -> Unit) {
    enum class Source(val title: String, val steps: String, val link: String? = null) {
        WHATSAPP("WhatsApp", "1. Open a chat you write in a lot, then tap the three dots, More, Export chat.\n" +
            "2. Pick Without media, and save the file to My Files or Google Drive.\n" +
            "3. Come back here and choose the file. You can pick several chats at once."),
        MESSENGER("Messenger or Instagram", "1. Tap Open Facebook below and ask for a download of your information. Pick only Messages, and JSON as the format.\n" +
            "2. Facebook tells you when it's ready, which can take a while. Download the file.\n" +
            "3. Come back here and choose it. Encrypted chats aren't in that file.",
            "https://accountscenter.facebook.com/info_and_permissions/dyi/"),
        TEXTS("Text messages", "1. Get the free app SMS Backup & Restore and make a backup of your messages on this phone.\n" +
            "2. Come back here and choose the file. It starts with \"sms\".",
            "https://play.google.com/store/apps/details?id=com.riteshsahu.SMSBackupRestore"),
        SWIFTKEY("SwiftKey", "1. In SwiftKey, sign in with a Microsoft account and turn on Backup & Sync.\n" +
            "2. Open OneDrive with the same account, go to Apps, then SwiftKey, and download vocabulary.txt.\n" +
            "3. Come back here and choose the file.", "https://onedrive.live.com"),
    }

    /** What it's doing or did last, as years of chats can take a minute. Empty before the first time. */
    var status = ""
        private set
    private var busy = false
    private val picker = screen.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) read(it) }

    private fun say(words: String) {
        status = words
        changed()
    }

    fun offer() {
        if (busy) return
        val all = Source.entries
        Sheet(screen, "Learn from old chats")
            .text("Gives the keyboard a head start with how you already write. Only your own messages count, they're read on your phone, and it keeps just your words. They're not sent anywhere, except in your encrypted backup if that's on. Codes with numbers are skipped, but a password made only of letters could be learned if you wrote it several times.\n\nSee or delete them in keyboard settings > Suggestions > \"Learned words\".")
            .choices(all.map { it.title }, -1) { explain(all[it]) }
            .show()
    }

    private fun explain(source: Source) {
        val sheet = Sheet(screen, source.title).text(source.steps)
        if (source.link != null) sheet.button(when (source) {
            Source.MESSENGER -> "Open Facebook"
            Source.TEXTS -> "Get the app"
            else -> "OneDrive"
        }, Parts.Kind.SOFT, stay = true) { open(source.link) }
        sheet.button("Choose file") {
            try {
                picker.launch(arrayOf("*/*")) // file apps disagree on what kind of file these are
            } catch (_: ActivityNotFoundException) {
                say("No app to choose files with")
            }
        }.show()
    }

    private fun open(link: String) = try {
        screen.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
    } catch (_: ActivityNotFoundException) {
        say("No app to open this with")
    }

    private fun read(files: List<Uri>) {
        if (busy) return
        busy = true
        say("Reading your messages. You can keep using your phone.")
        thread {
            val chats = OldChats()
            var broken = 0
            for (file in files) {
                try {
                    screen.contentResolver.openInputStream(file)?.use { chats.read(nameOf(file), it) } ?: broken++
                } catch (e: Exception) { // whatever a file app or a strange file can throw
                    Diag.log(screen, "old chats: can't read a file, ${e.javaClass.simpleName}")
                    broken++
                }
            }
            back { choose(chats, broken) }
        }
    }

    private fun nameOf(file: Uri): String =
        screen.contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: file.lastPathSegment.orEmpty()

    internal fun choose(chats: OldChats, broken: Int) {
        val mine = chats.people[OldChats.ME]
        val names = chats.people.entries.filter { it.key != OldChats.ME }.sortedWith(compareBy({ -it.value.chats }, { -it.value.messages })).take(12).map { it.key }
        when {
            names.isNotEmpty() -> {
                var picked = false
                Sheet(screen, "Which one is you?").text("Only your own messages are used.").choices(names, -1) {
                    picked = true
                    learn(listOfNotNull(mine, chats.people[names[it]]).map { p -> p.words }, chats.learnedWords)
                }.onClose { if (!picked) { busy = false; say("") } }.show()
            }
            mine != null || chats.learnedWords.isNotEmpty() -> learn(listOfNotNull(mine?.words), chats.learnedWords)
            else -> {
                busy = false
                say(when {
                    chats.sawWebPages -> "This download has web pages. Ask for JSON instead."
                    broken > 0 -> "This file can't be read"
                    else -> "No messages found in this file"
                })
            }
        }
    }

    private fun learn(counts: List<WordCounts>, learnedElsewhere: Set<String>) {
        say("Learning your words. You can keep using your phone.")
        val app = screen.applicationContext
        thread {
            val words = try {
                ChatLesson.teach(app, WordCounts.sum(counts), learnedElsewhere)
            } catch (e: Exception) {
                Diag.log(app, "old chats: can't learn, ${e.javaClass.simpleName}")
                -1
            }
            back {
                busy = false
                say(when (words) {
                    -1 -> "That didn't work. Try again."
                    0 -> "Nothing new to learn here"
                    1 -> "Done. Learned 1 word."
                    else -> "Done. Learned from $words of your words."
                })
            }
        }
    }

    private fun back(then: () -> Unit) = screen.runOnUiThread { if (!screen.isDestroyed) then() }
}
