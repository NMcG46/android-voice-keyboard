// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.os.Build
import android.util.LruCache
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLinks
import androidx.annotation.WorkerThread

/**
 * The useful parts of copied text, such as a code, a phone number or an address, to paste on their own.
 * Everything is found on the phone.
 */
object ClipPieces {
    private const val MAX_PIECES = 6
    private const val MAX_TEXT = 4000

    private val CODE_WORD = Regex("""\b(code|otp|pin|passcode|verification|verify|one[- ]time|2fa|security)\b""", RegexOption.IGNORE_CASE)
    private val CODE = Regex("""(?<![\w.,:/$€£#@+-])(?:[A-Z]{1,3}-)?(\d{3}[- ]\d{3}|\d{4,8}|(?=[A-Z0-9]*\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{5,8})(?![\w/@-]|[.,:]\d)""")
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)*\.[A-Za-z]{2,}""")
    private val LINK = Regex("""\b(?:https?://|www\.)[^\s<>"]+|(?<![\w@.])(?:[a-z0-9-]+\.)+(?:com|org|net|io|co|app|dev|me|us|ca|uk|edu|gov|info|biz|ai|gg|tv)(?:/[^\s<>"]*)?(?![\w@])""", RegexOption.IGNORE_CASE)
    private val PHONE = Regex("""(?<![\w.,/$€£#-])(?:\+\d{1,3}[ .-]?)?(?:\(\d{2,4}\)[ .-]?|\d{2,4}[ .-])\d{3,4}[ .-]?\d{3,4}(?!\w|[-./]\d)|(?<![\w.,/$€£#-])\+?\d{10,13}(?![\w/-])""")

    private val classifierTypes = listOf(TextClassifier.TYPE_ADDRESS, TextClassifier.TYPE_DATE, TextClassifier.TYPE_DATE_TIME,
        TextClassifier.TYPE_PHONE, TextClassifier.TYPE_FLIGHT_NUMBER)

    /** Only memory: what was copied is not written anywhere. */
    private val cache = LruCache<String, List<String>>(30)

    /** What an earlier [find] found, or null. */
    fun known(text: String): List<String>? = cache.get(text)

    @WorkerThread
    fun find(context: Context, text: String): List<String> {
        cache.get(text)?.let { return it }
        return pick(text, fromClassifier(context, text.take(MAX_TEXT))).also { cache.put(text, it) }
    }

    /** [extra]: more parts, found by the phone's own text classifier */
    internal fun pick(text: String, extra: List<IntRange> = emptyList()): List<String> {
        val start = text.take(MAX_TEXT)
        val found = mutableListOf<IntRange>()
        fun add(range: IntRange) {
            if (!range.isEmpty() && found.none { it.first <= range.last && range.first <= it.last }) found += range
        }
        EMAIL.findAll(start).forEach { add(it.range) }
        LINK.findAll(start).forEach { add(it.range.first..it.range.first + it.value.trimEnd('.', ',', ')', '!', '?', ';', ':', '\'', '"').lastIndex) }
        val codes = if (!CODE_WORD.containsMatchIn(start)) emptyList()
            else CODE.findAll(start).mapNotNull { it.groups[1]?.range }.filterNot { isYear(start, it) }.toList()
        codes.forEach(::add)
        PHONE.findAll(start).forEach { add(it.range) }
        extra.forEach(::add)
        val whole = text.trim()
        // a code is what a message with a code is copied for
        return found.sortedWith(compareBy({ it !in codes }, { it.first }))
            .map { start.substring(it).trim() }
            .filter { it.isNotEmpty() && it != whole }
            .distinct().take(MAX_PIECES)
    }

    /** in "Your code is 482913, valid until 1 May 2026" the year is no code */
    private fun isYear(text: String, range: IntRange): Boolean {
        val number = text.substring(range).toIntOrNull() ?: return false
        return number in 1990..2099 && MONTH_BEFORE.containsMatchIn(text.substring(0, range.first))
    }
    private val MONTH_BEFORE = Regex("""(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?(?: \d{1,2}(?:st|nd|rd|th)?,?)? ?$""", RegexOption.IGNORE_CASE)

    private fun fromClassifier(context: Context, text: String): List<IntRange> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || text.isBlank()) return emptyList()
        return runCatching {
            val classifier = context.getSystemService(TextClassificationManager::class.java).textClassifier
            val request = TextLinks.Request.Builder(text.take(classifier.maxGenerateLinksTextLength))
                .setEntityConfig(TextClassifier.EntityConfig.createWithExplicitEntityList(classifierTypes))
                .build()
            classifier.generateLinks(request).links.map { it.start until it.end }
        }.getOrDefault(emptyList())
    }
}
