package com.kafkasl.phonewhisper

import android.content.Context
import android.content.Intent
import android.net.Uri

/** What the About page shows. All of it is inside the app, so it works offline. */
object About {
    const val REPOSITORY = "https://github.com/NMcG46/android-voice-keyboard"
    /** The model named in this repository's commits. Add a new one here when it starts helping. */
    const val CLAUDE = "Claude Opus 5.6"
    private const val NOTES = "release-notes.txt"
    /** The full download, written down once a release is out, since it can't be known before. */
    private const val SIZE = "Size: "
    private const val LICENSES = "licenses"
    /** Longer addresses get cut off or refused on the way to GitHub. */
    private const val LONGEST_LINK = 7000

    data class Note(val version: String, val lines: List<String>, val size: String = "")
    data class Credit(val name: String, val about: String, val link: String)

    val CREDITS = listOf(
        Credit("LeanType", "The keyboard. GPL 3.", "https://github.com/LeanBitLab/LeanType"),
        Credit("HeliBoard", "The keyboard LeanType is made from, itself made from Android's own. GPL 3.", "https://github.com/Helium314/HeliBoard"),
        Credit("LeanType Swipe Plugin", "Typing by swiping. MIT.", "https://github.com/LeanBitLab/LeanType-Swipe-Plugin"),
        Credit("Phone Whisper", "By kafkasl. The bubble and dictation started from it. Apache 2.0.", "https://github.com/kafkasl/phone-whisper"),
        Credit("OpenWispr", "Rules for cleaning up words on the phone. MIT.", "https://github.com/RohitAg13/openWispr"),
        Credit("sherpa-onnx", "Speech to text on the phone. Apache 2.0.", "https://github.com/k2-fsa/sherpa-onnx"),
        Credit("Parakeet 110M", "Reads your voice on the phone. By NVIDIA. CC BY 4.0.", "https://huggingface.co/nvidia/parakeet-tdt_ctc-110m"),
        Credit("Manrope", "The typeface. Open Font License.", "https://github.com/sharanda/manrope"),
    )

    fun view(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link))

    fun read(ctx: Context, file: String) = ctx.assets.open(file).bufferedReader().use { it.readText() }

    /** Newest first. Every release adds its own, and scripts/release.sh refuses to build without one. */
    fun notes(ctx: Context): List<Note> = parseNotes(read(ctx, NOTES))

    internal fun parseNotes(text: String): List<Note> = text.trim().split(Regex("\\n\\s*\\n")).map { block ->
        val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
        Note(lines.first(), lines.drop(1).filter { it.startsWith("- ") }.map { it.removePrefix("- ") },
            lines.firstOrNull { it.startsWith(SIZE) }?.removePrefix(SIZE).orEmpty())
    }

    /** Name and file of each license text that comes with the app. */
    fun licenses(ctx: Context): List<Pair<String, String>> = ctx.assets.list(LICENSES).orEmpty().sorted()
        .map { it.removeSuffix(".txt").replace('-', ' ') to "$LICENSES/$it" }

    /** A new, filled-in issue on GitHub. Nothing is sent until the person presses Submit there. */
    fun issue(said: String, details: String): String {
        val title = said.trim().lineSequence().first().take(80)
        fun link(body: String) = Uri.parse("$REPOSITORY/issues/new").buildUpon()
            .appendQueryParameter("title", title).appendQueryParameter("body", body).build().toString()
        var lines = details.lines()
        while (true) {
            val link = link("${said.trim()}\n\n```\n${lines.joinToString("\n")}\n```")
            if (link.length <= LONGEST_LINK || lines.isEmpty()) return link
            lines = lines.dropLast(maxOf(1, lines.size / 10))
        }
    }
}
