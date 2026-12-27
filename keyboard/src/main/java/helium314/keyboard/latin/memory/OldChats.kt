// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.memory

import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedReader
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Reads files that other apps hand out: WhatsApp chats (.txt or .zip), a Messenger or Instagram download (.json or .zip),
 * text messages from SMS Backup & Restore (.xml), and SwiftKey's list of learned words (vocabulary.txt).
 * Nothing is kept but how often each person used which words, and everything is read piece by piece, as these files can be huge.
 */
class OldChats {
    /** What each person wrote, by name. */
    val people = LinkedHashMap<String, Person>()
    /** Words another keyboard learned. They come without how often they were used. */
    val learnedWords = LinkedHashSet<String>()
    /** A Messenger download made as web pages, which can't be read. */
    var sawWebPages = false
        private set

    class Person {
        /** In how many chats they wrote. The owner of the phone is in all of them. */
        var chats = 0
        var messages = 0
        val words = WordCounts()
    }

    private val inThisChat = HashSet<String>()

    /** [name] is the file's name. Can take a while, and throws an [IOException] for a file that is damaged. */
    fun read(name: String, stream: InputStream) {
        val lower = name.lowercase()
        when {
            lower.endsWith(".zip") -> readZip(stream)
            else -> readOne(lower, stream.bufferedReader())
        }
    }

    private fun readZip(stream: InputStream) {
        ZipInputStream(stream.buffered()).use { zip ->
            while (true) {
                val entry = try { zip.nextEntry } catch (e: IllegalArgumentException) { throw ZipException(e.message) } ?: break
                val name = entry.name.lowercase()
                if (entry.isDirectory || READABLE.none { name.endsWith(it) }) continue
                val open = object : FilterInputStream(zip) { override fun close() {} } // the next file is still to come
                try {
                    readOne(name, open.bufferedReader())
                } catch (_: IllegalStateException) { // other lists in the same download
                } catch (_: EOFException) { // cut off
                } catch (_: android.util.MalformedJsonException) {
                }
            }
        }
    }

    private fun readOne(name: String, reader: BufferedReader) {
        inThisChat.clear()
        reader.mark(LOOK_AHEAD)
        val start = CharArray(LOOK_AHEAD / 2).let { String(it, 0, maxOf(0, reader.read(it))) }.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        reader.reset()
        when {
            start.startsWith("<!doctype html", true) || start.startsWith("<html", true) || name.endsWith(".html") -> sawWebPages = true
            start.startsWith("<") -> readTexts(reader)
            start.startsWith("{") || start.startsWith("[") && name.endsWith(".json") -> readJson(reader)
            name.endsWith(".json") || name.endsWith(".xml") -> Unit
            start.lineSequence().any { WHATSAPP.find(tidy(it)) != null } -> readWhatsApp(reader)
            else -> readWordList(reader)
        }
        inThisChat.clear()
    }

    private fun add(who: String, text: String) {
        val name = who.trim().ifEmpty { return }
        if (text.isBlank() || NOT_WRITTEN.containsMatchIn(text)) return
        val person = people.getOrPut(name) { if (people.size >= MOST_PEOPLE) return else Person() }
        if (inThisChat.add(name)) person.chats++
        person.messages++
        person.words.add(text.take(LONGEST_MESSAGE))
    }

    // --- WhatsApp ---

    private fun readWhatsApp(reader: BufferedReader) {
        var who = ""
        val text = StringBuilder()
        while (true) {
            val line = tidy(reader.readLine() ?: break)
            val start = WHATSAPP.find(line)
            if (start == null) {
                if (text.length < LONGEST_MESSAGE) text.append('\n').append(line)
                continue
            }
            add(who, text.toString())
            text.setLength(0)
            // a dated line without a name is about the chat, such as someone joining
            val rest = line.substring(start.range.last + 1)
            val colon = rest.indexOf(": ").takeIf { it > 0 } ?: if (rest.endsWith(':')) rest.length - 1 else -1
            who = if (colon > 0) rest.take(colon) else ""
            if (colon > 0) text.append(rest.drop(colon + 1).removeSuffix("<This message was edited>"))
        }
        add(who, text.toString())
    }

    /** WhatsApp puts invisible marks and narrow spaces around dates and names. */
    private fun tidy(line: String) = line.filter { it != '\u200E' && it != '\u200F' && it != '\uFEFF' }.replace('\u202F', ' ').replace('\u00A0', ' ')

    // --- Messenger and Instagram ---

    private fun readJson(reader: Reader) {
        val json = JsonReader(reader)
        json.isLenient = true
        walk(json, 0)
    }

    /** Looks for messages at any depth, as the two kinds of download name things differently. */
    private fun walk(json: JsonReader, depth: Int) {
        when (if (depth > 40) null else json.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                json.beginArray()
                while (json.hasNext()) walk(json, depth + 1)
                json.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                var who: String? = null
                var text: String? = null
                json.beginObject()
                while (json.hasNext()) {
                    val key = json.nextName()
                    val isText = json.peek() == JsonToken.STRING
                    when {
                        isText && (key == "sender_name" || key == "senderName") -> who = json.nextString()
                        isText && (key == "content" || key == "text") -> text = json.nextString()
                        else -> walk(json, depth + 1)
                    }
                }
                json.endObject()
                if (who != null && text != null) add(repaired(who), repaired(text))
            }
            else -> json.skipValue()
        }
    }

    /** These downloads write each byte of an accent or emoji as a letter of its own. */
    private fun repaired(text: String): String {
        if (text.none { it.code in 0x80..0xFF } || text.any { it.code > 0xFF }) return text
        val fixed = String(text.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        return if ('\uFFFD' in fixed) text else fixed
    }

    // --- Text messages ---

    /**
     * Picks the sent messages out of the tags. Pictures sit in the same file as very long values, which a normal
     * reader would load whole.
     */
    private fun readTexts(reader: BufferedReader) {
        var sentPicture = false // inside a sent message with pictures, where the text is in a part of its own
        while (true) {
            if (!skipTo(reader, '<')) return
            val tag = readTag(reader) ?: return
            when (tag.name) {
                "sms" -> if (tag["type"] == "2") add(ME, tag["body"])
                "mms" -> sentPicture = tag["msg_box"] == "2"
                "/mms" -> sentPicture = false
                "part" -> if (sentPicture && tag["ct"] == "text/plain") add(ME, tag["text"])
            }
        }
    }

    private class Tag(val name: String, private val values: Map<String, String>) {
        operator fun get(key: String) = values[key].orEmpty()
    }

    private fun skipTo(reader: Reader, end: Char): Boolean {
        while (true) {
            val c = reader.read()
            if (c == -1) return false
            if (c == end.code) return true
        }
    }

    private fun readTag(reader: Reader): Tag? {
        val name = StringBuilder()
        var c = reader.read()
        while (c != -1 && c != '>'.code && !c.toChar().isWhitespace()) {
            if (name.length < 40) name.append(c.toChar())
            if (name.startsWith("!--")) { // a comment can hold anything
                var dashes = 0
                while (true) {
                    c = reader.read()
                    if (c == -1) return null
                    if (c == '>'.code && dashes >= 2) return Tag("", emptyMap())
                    dashes = if (c == '-'.code) dashes + 1 else 0
                }
            }
            c = reader.read()
        }
        val values = HashMap<String, String>()
        val key = StringBuilder()
        while (c != -1 && c != '>'.code) {
            if (c == '"'.code || c == '\''.code) {
                val value = StringBuilder()
                val quote = c
                while (true) {
                    c = reader.read()
                    if (c == -1) return null
                    if (c == quote) break
                    if (value.length < LONGEST_MESSAGE) value.append(c.toChar())
                }
                values[key.toString()] = unescape(value.toString())
                key.setLength(0)
            } else if (c != '='.code && !c.toChar().isWhitespace() && key.length < 40) key.append(c.toChar())
            c = reader.read()
        }
        return Tag(name.toString(), values)
    }

    /** Emoji come as two halves, `&#55357;&#56832;`, which only make sense side by side. */
    private fun unescape(text: String) = if ('&' !in text) text else ESCAPED.replace(text) {
        val code = it.groupValues[1]
        when {
            code.startsWith("#x") -> code.drop(2).toIntOrNull(16)
            code.startsWith("#") -> code.drop(1).toIntOrNull()
            else -> NAMED[code]?.code
        }?.let { n -> if (n in 1..0xFFFF) n.toChar().toString() else if (n in 0x10000..0x10FFFF) String(Character.toChars(n)) else " " } ?: " "
    }

    // --- Words another keyboard learned ---

    private fun readWordList(reader: BufferedReader) {
        while (learnedWords.size < MOST_WORDS) {
            val line = reader.readLine() ?: return
            if (line.length > 200 || line.startsWith("#")) continue
            val word = line.substringBefore('\t').trim().trim('"', ',').replace('\u2019', '\'')
            if (WordCounts.WORD.matches(word)) learnedWords += word
        }
    }

    companion object {
        /** The name used for the owner's own texts, where the file says which ones those are. */
        const val ME = "\u0000me"
        private const val LOOK_AHEAD = 16_384
        private const val LONGEST_MESSAGE = 5_000
        private const val MOST_PEOPLE = 2_000
        private const val MOST_WORDS = 100_000
        private val READABLE = listOf(".txt", ".json", ".xml", ".html")
        /** "[1/15/24, 10:30:45 AM] ", "26.10.2025, 20:40 - " */
        private val WHATSAPP = Regex("^\\[?\\d{1,4}[./-]\\d{1,2}[./-]\\d{1,4},? +\\d{1,2}[:.]\\d{2}(?:[:.]\\d{2})?(?: ?[AaPp]\\.? ?[Mm]\\.?)?(?:\\] | - )")
        /** Put there by the app. */
        private val NOT_WRITTEN = Regex("^\\s*(?:<[^>]*>\\s*$|null\\s*$|(?:image|video|audio|sticker|GIF|document|Contact card) omitted|This message was deleted|You deleted this message" +
            "|You unsent a message|Missed (?:voice|video) call|Reacted .{1,20} to your message|Liked a message\\s*$|.{1,60} sent an? (?:attachment|photo|video|sticker|link|GIF|voice message)\\.)")
        private val ESCAPED = Regex("&(#x[0-9a-fA-F]{1,6}|#\\d{1,7}|amp|lt|gt|quot|apos);")
        private val NAMED = mapOf("amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'')
    }
}

/** How often words, and one word after another, were used. */
class WordCounts {
    val words = HashMap<String, Int>()
    /** Two or three words in a row, with spaces in between. An empty first word is the start of a sentence. */
    val phrases = HashMap<String, Int>()
    /** How often a word began a sentence, where a capital says nothing about it. */
    val firsts = HashMap<String, Int>()

    fun add(text: String) {
        for (sentence in SENTENCE_END.split(NOT_WORDS.replace(text, " \n "))) {
            var before = listOf("") // up to two words, or the start of the sentence
            var end = -1
            for (match in WORD.findAll(sentence)) {
                val word = match.value.replace('\u2019', '\'')
                // letters stuck to a number or a sign are part of a code or a name for something
                val glued = listOf(sentence.getOrNull(match.range.first - 1), sentence.getOrNull(match.range.last + 1)).any { it != null && (it.isDigit() || it in "_@#/\\") }
                if (glued || word.length > LONGEST_WORD) { before = emptyList(); end = match.range.last; continue }
                val follows = end < 0 || sentence.substring(end + 1, match.range.first).all { it == ' ' || it == ',' }
                if (end < 0) count(firsts, word)
                if (!follows) before = emptyList()
                count(words, word)
                for (i in before.indices) count(phrases, (before.drop(i) + word).joinToString(" "))
                before = (before + word).takeLast(2)
                end = match.range.last
            }
        }
    }

    private fun count(counts: HashMap<String, Int>, key: String) {
        val now = counts[key]
        if (now != null || counts.size < MOST) counts[key] = (now ?: 0) + 1
    }

    companion object {
        fun sum(all: List<WordCounts>) = WordCounts().apply {
            for (one in all) for ((to, from) in listOf(words to one.words, phrases to one.phrases, firsts to one.firsts))
                for ((key, used) in from) to[key] = (to[key] ?: 0) + used
        }

        val WORD = Regex("\\p{L}+(?:['\u2019-]\\p{L}+)*")
        private val SENTENCE_END = Regex("[.!?:;\\n]+")
        /** Web and mail addresses. */
        private val NOT_WORDS = Regex("(?i)\\b(?:https?://|www\\.)\\S+|\\S+@\\S+|\\b[a-z0-9-]+\\.(?:com|net|org|io|co|gov|edu)\\b\\S*")
        private const val LONGEST_WORD = 30
        private const val MOST = 150_000
    }
}
