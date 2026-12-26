package com.kafkasl.phonewhisper

import com.kafkasl.phonewhisper.Look.Icon

/** Finds any setting in the app by everyday words. */
object AppSearch {
    /** [title] is the name of the row on its [page], which the search opens and lights up. [words] are other ways to ask for it. */
    data class Entry(val title: String, val words: String, val page: MainActivity.Page?, val icon: Icon, val screen: String = "")

    private fun e(page: MainActivity.Page, icon: Icon, title: String, words: String) = Entry(title, words, page, icon)

    val APP = listOf(
        e(MainActivity.Page.BUBBLE, Icon.BUBBLE, "How it works", "bubble tap hold press talk record button"),
        e(MainActivity.Page.BUBBLE, Icon.KEYBOARD, "Keep it on screen", "bubble always show hide visible"),
        e(MainActivity.Page.BUBBLE, Icon.UPDATE, "Reset its place", "bubble move position spot corner lost"),
        e(MainActivity.Page.BUBBLE, Icon.PHONE, "Talk without a keyboard", "bubble quick settings tile panel swipe copy"),
        e(MainActivity.Page.BUBBLE, Icon.BLOCK, "Blocked apps", "bubble hide in app bank private never"),
        e(MainActivity.Page.BUBBLE, Icon.BATTERY, "It keeps disappearing?", "bubble gone missing battery sleep closes stops"),
        e(MainActivity.Page.VOICE, Icon.SOUND, "Start sound", "mic beep tone noise volume marimba quiet mute"),
        e(MainActivity.Page.VOICE, Icon.MIC, "Focus on my voice", "background noise other people loud room microphone"),
        e(MainActivity.Page.VOICE, Icon.CLOCK, "Longest dictation", "time limit seconds long recording length"),
        e(MainActivity.Page.WORDS, Icon.BOOK, "Words to recognize", "names dictionary spelling business vocabulary people"),
        e(MainActivity.Page.WORDS, Icon.PEN, "Writing style", "tone punctuation capitals emoji"),
        e(MainActivity.Page.WORDS, Icon.LEARN, "Learn from my fixes", "learned corrections mistakes forget wrong word"),
        e(MainActivity.Page.MESSAGES, Icon.TEXT, "Live words in the box", "messages see while talking preview typing"),
        e(MainActivity.Page.MESSAGES, Icon.PEN, "Language", "english spanish translate speak"),
        e(MainActivity.Page.MESSAGES, Icon.DONE, "Clean up my words", "um filler grammar punctuation tidy fix"),
        e(MainActivity.Page.MESSAGES, Icon.CHAT, "Use the chat for context", "messages privacy conversation screen read"),
        e(MainActivity.Page.LOOK, Icon.MOON, "Dark", "theme mode night black color"),
        e(MainActivity.Page.LOOK, Icon.MOON, "Light", "theme mode day white color"),
        e(MainActivity.Page.LOOK, Icon.MOON, "Same as your phone", "theme automatic color"),
        e(MainActivity.Page.HOME, Icon.CLOCK, "Recent", "history old messages lost recordings again copy"),
        e(MainActivity.Page.HOME, Icon.PHONE, "Backup", "offline no internet limit download on phone"),
        e(MainActivity.Page.HOME, Icon.KEYBOARD, "Keyboard", "type keys switch turn on gboard samsung"),
        e(MainActivity.Page.HELP, Icon.HELP, "Test everything", "check working broken problem fix report"),
        e(MainActivity.Page.HELP, Icon.GUIDE, "Setup guide", "start again install permission"),
        e(MainActivity.Page.HELP, Icon.PLAY, "Practice", "try test learn"),
        e(MainActivity.Page.HELP, Icon.CLOSE, "Stop and keep my words", "cancel red cross x"),
        e(MainActivity.Page.HELP, Icon.CLOCK, "Get a message back", "lost deleted history"),
        e(MainActivity.Page.HELP, Icon.SOUND, "Change key sounds and buzzing", "vibration haptic click pop keyboard"),
        e(MainActivity.Page.HELP, Icon.KEYBOARD, "Switch keyboards", "gboard samsung change picker"),
        e(MainActivity.Page.SPEECH, Icon.MIC, "Use an online service", "google gemini elevenlabs offline internet"),
        e(MainActivity.Page.SPEECH, Icon.KEY, "Google key", "api gemini free limit account paste"),
        e(MainActivity.Page.SPEECH, Icon.BOOK, "Instructions", "prompt cleanup model address"),
        e(MainActivity.Page.ABOUT, Icon.PHONE, "Storage", "space size megabytes mb room"),
        e(MainActivity.Page.ABOUT, Icon.UPDATE, "Version", "update new newest install release notes what's new"),
        e(MainActivity.Page.ABOUT, Icon.BUG, "Report a bug", "problem broken feedback idea feature"),
        e(MainActivity.Page.ABOUT, Icon.CODE, "GitHub", "code source"),
        e(MainActivity.Page.ABOUT, Icon.LEARN, "Built with", "claude ai anthropic opus made"),
        e(MainActivity.Page.ABOUT, Icon.BOOK, "Credits", "open source license thanks"),
    )

    /** Words that say nothing about what is wanted. */
    private val empty = setOf("a", "an", "the", "my", "me", "i", "to", "do", "how", "is", "it", "can", "of", "for", "on", "in", "and", "turn", "change", "make", "set", "setting", "settings")
    private val gap = Regex("[^\\p{L}\\p{N}]+")
    private fun split(text: String) = text.lowercase().split(gap).filter { it.isNotEmpty() }

    /** Best first. Every word asked for has to fit. Near misses only count when nothing fits as it is typed. */
    fun find(asked: String, all: List<Entry>) = find(asked, all, false).ifEmpty { find(asked, all, true) }

    private fun find(asked: String, all: List<Entry>, typos: Boolean): List<Entry> {
        val typed = split(asked)
        val wanted = typed.filterNot { it in empty }.ifEmpty { typed }
        if (wanted.isEmpty()) return emptyList()
        return all.mapNotNull { e ->
            val title = split(e.title)
            val more = split(e.words) + split(e.page?.title ?: "keyboard")
            val scores = wanted.map { w -> maxOf(fit(w, title, typos) * 2, fit(w, more, typos)) }
            if (scores.any { it == 0 }) null else e to scores.sum()
        }.sortedByDescending { it.second }.map { it.first }
    }

    private fun fit(word: String, within: List<String>, typos: Boolean): Int = when {
        word in within -> 4
        within.any { it.startsWith(word) } -> 3
        typos && word.length >= 4 && within.any { it.length >= 4 && (word.startsWith(it) || Faithful.distance(word, it.take(word.length + 1)) <= 1) } -> 1
        else -> 0
    }
}
