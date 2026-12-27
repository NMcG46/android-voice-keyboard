// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.details

import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.latin.utils.InputTypeUtils

/** Something the user types whole again and again. */
data class Detail(val text: String, val kind: Kind, val uses: Int, val lastUse: Long) {
    enum class Kind { EMAIL, USERNAME, PHONE, ADDRESS }
}

/**
 * Something to offer: it takes the place of the [replaces] characters before the cursor. [ending] is set when it only
 * completes an email address, and is what gets shown.
 */
data class Offer(val text: String, val replaces: Int, val ending: String? = null)

/** What a text box is for. [asked]: the details it wants. [free]: any text goes in, so details can turn up anywhere. */
data class BoxKind(val asked: Set<Detail.Kind>, val free: Boolean) {
    companion object {
        private val NOTHING = BoxKind(emptySet(), false)
        // one-time codes, cards and other secrets. Names of fields, so only whole words count
        private val SECRET = Regex("\\b(pass(word|code|phrase)?|pwd|code|otp|pin|cvv|cvc|card|ssn|social security|security|account number|routing|iban|token|search)\\b")
        private val EMAIL = Regex("\\be-?mail\\b")
        private val PHONE = Regex("\\b(phone|mobile|cell)\\b")
        private val USERNAME = Regex("\\b(user ?(name|id)|login|handle)\\b")
        private val ADDRESS = Regex("\\b(street|(home|shipping|billing|mailing|delivery) address|address( line)? ?1?)\\b")

        /**
         * Nothing for passwords, codes, cards and web addresses. Whether the app asks keyboards not to learn makes no
         * difference: sign-in pages do, and that is where an account name is needed most.
         */
        fun of(info: EditorInfo): BoxKind {
            val type = info.inputType
            if (InputTypeUtils.isAnyPasswordInputType(type)) return NOTHING
            val name = "${info.hintText ?: ""} ${info.label ?: ""} ${info.fieldName ?: ""}".lowercase().replace('_', ' ')
            if (SECRET.containsMatchIn(name)) return NOTHING
            val asked = mutableSetOf<Detail.Kind>()
            if (EMAIL.containsMatchIn(name)) asked += Detail.Kind.EMAIL
            if (PHONE.containsMatchIn(name)) asked += Detail.Kind.PHONE
            if (USERNAME.containsMatchIn(name)) asked += Detail.Kind.USERNAME
            when (type and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_PHONE -> return BoxKind(setOf(Detail.Kind.PHONE), false)
                InputType.TYPE_CLASS_NUMBER -> return BoxKind(asked intersect setOf(Detail.Kind.PHONE), false)
                InputType.TYPE_CLASS_TEXT -> {}
                else -> return NOTHING
            }
            when (type and InputType.TYPE_MASK_VARIATION) {
                InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_FILTER -> return NOTHING
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> asked += Detail.Kind.EMAIL
                InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS -> asked += Detail.Kind.ADDRESS
            }
            if (asked.isEmpty() && ADDRESS.containsMatchIn(name)) asked += Detail.Kind.ADDRESS
            return BoxKind(asked, asked.isEmpty())
        }
    }
}

/** Finds, counts and offers details. No Android, no threads. */
object Details {
    const val MOST = 60
    private const val SHORTEST_IN_TEXT = 2
    private const val LONGEST = 80

    private val EMAIL = Regex("(?<![\\w.%+@/:-])[A-Za-z0-9](?:[A-Za-z0-9._%+-]{0,62}[A-Za-z0-9_%+-])?@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.){1,3}[A-Za-z]{2,12}(?![\\w@/-]|\\.\\w)")
    /** Written the way only phone numbers are. */
    private val PHONE = Regex("(?<![\\w+-])(?:\\+?1[ .-]?)?(?:\\([2-9]\\d{2}\\) ?|[2-9]\\d{2}[ .-])\\d{3}[ .-]\\d{4}(?![\\w-])|(?<![\\w+])\\+[1-9]\\d{0,2}(?:[ .-]?\\d{2,4}){2,5}(?![\\w-])")
    private val STREET = Regex("(?<![\\w-])\\d{1,6}[A-Za-z]? (?:(?:[NSEW]|[NS][EW])\\.? )?(?:[A-Za-z0-9'.-]+ ){1,4}(?:street|st|avenue|ave|road|rd|drive|dr|lane|ln|court|ct|circle|cir|boulevard|blvd|way|place|pl|terrace|ter|trail|trl|parkway|pkwy|highway|hwy)\\b\\.?(?:,? (?:apt|unit|suite|ste|#)\\.? ?[A-Za-z0-9]{1,6}\\b)?", RegexOption.IGNORE_CASE)
    /** The end of an address goes on after the street: city, state and zip code. */
    private val CITY = Regex("^,? [A-Za-z][A-Za-z .'-]{1,30},? (?:[A-Z]{2}|[A-Z][a-z]+(?: [A-Z][a-z]+)?),? \\d{5}(?:-\\d{4})?(?!\\d)")
    private val USERNAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{2,39}")

    /** The usual ones, most common first. */
    private val ENDINGS = listOf("gmail.com", "outlook.com", "yahoo.com", "icloud.com", "hotmail.com", "aol.com", "live.com",
        "msn.com", "comcast.net", "me.com", "proton.me", "att.net", "verizon.net")

    /** The details in [text], which was typed into a box of this [box] kind. */
    fun find(text: String, box: BoxKind): List<Pair<String, Detail.Kind>> {
        val whole = text.trim()
        if (box.asked.isEmpty() && !box.free || whole.isEmpty()) return emptyList()
        val found = LinkedHashMap<String, Detail.Kind>()
        for (email in EMAIL.findAll(whole)) found[email.value] = Detail.Kind.EMAIL
        for (phone in PHONE.findAll(whole)) if (isPhone(phone.value)) found[phone.value] = Detail.Kind.PHONE
        if (Detail.Kind.PHONE in box.asked && whole.none { it.isLetter() } && isPhone(whole)) found[whole] = Detail.Kind.PHONE
        if (box.free || Detail.Kind.ADDRESS in box.asked) for (street in STREET.findAll(whole)) {
            // "3 people on the way" is written without capitals
            if (box.free && !street.value.split(' ').drop(1).first().first().let { it.isUpperCase() || it.isDigit() }) continue
            val rest = CITY.find(whole.substring(street.range.last + 1))?.value ?: ""
            if (street.value.length + rest.length <= LONGEST) found[street.value + rest] = Detail.Kind.ADDRESS
        }
        // only where a name is asked for: elsewhere any word looks like one
        if (Detail.Kind.USERNAME in box.asked && found.isEmpty() && USERNAME.matches(whole) && whole.any { it.isLetter() })
            found[whole] = Detail.Kind.USERNAME
        return found.toList()
    }

    /** [text] if it can be the name of an account, for a box that was followed by one for a password. */
    fun accountName(text: String): String? = text.trim().takeIf { USERNAME.matches(it) && it.any { char -> char.isLetter() } }

    /** Ten digits or with a country code, and nothing that could be a card number. */
    private fun isPhone(text: String): Boolean {
        val digits = text.filter { it.isDigit() }
        if (text.any { !it.isDigit() && it !in "+-. ()" }) return false
        return when {
            text.startsWith("+") -> digits.length in 9..13
            digits.length == 11 -> digits[0] == '1' && digits[1] >= '2'
            else -> digits.length == 10 && digits[0] >= '2' && digits[3] >= '2'
        }
    }

    /** The same detail, however it was written. */
    private fun key(text: String, kind: Detail.Kind) = when (kind) {
        Detail.Kind.PHONE -> text.filter { it.isDigit() }.takeLast(10)
        Detail.Kind.ADDRESS -> text.lowercase().filter { it.isLetterOrDigit() }
        else -> text.lowercase()
    }

    /** [known] after [found] was used once more. The way it was written last counts. */
    fun used(known: List<Detail>, found: List<Pair<String, Detail.Kind>>, now: Long): List<Detail> {
        val all = known.toMutableList()
        for ((text, kind) in found) {
            val key = key(text, kind)
            val old = all.find { it.kind == kind && key(it.text, kind) == key }
            if (old != null) all.remove(old)
            all.add(Detail(text, kind, (old?.uses ?: 0) + 1, now))
        }
        return all.sortedWith(compareByDescending<Detail> { it.uses }.thenByDescending { it.lastUse }).let { sorted ->
            if (sorted.size <= MOST) sorted
            // the one just used must not be the first to go
            else sorted - sorted.filter { it.lastUse != now }.takeLast(sorted.size - MOST).toSet()
        }
    }

    /** What fits [before], the text before the cursor, best first. */
    fun offers(before: String, box: BoxKind, known: List<Detail>): List<Offer> {
        if (box.asked.isEmpty() && !box.free) return emptyList()
        val line = before.substringAfterLast('\n').takeLast(LONGEST)
        val offers = LinkedHashMap<String, Offer>()
        val best = known.sortedWith(compareByDescending<Detail> { it.kind in box.asked }.thenByDescending { it.uses }.thenByDescending { it.lastUse })
        for (detail in best) {
            if (!box.free && detail.kind !in box.asked) continue
            val typed = typedPart(line, detail)
            if (typed >= detail.text.length && line.endsWith(detail.text)) return emptyList() // it is all there
            val enough = when {
                detail.kind in box.asked -> typed > 0 || line.isBlank()
                // among other words it must not get in the way
                else -> typed >= if (detail.uses > 1) SHORTEST_IN_TEXT else SHORTEST_IN_TEXT + 1
            }
            if (enough) offers.putIfAbsent(detail.text.lowercase(), Offer(detail.text, if (line.isBlank()) 0 else typed))
        }
        for (offer in endings(line, box, known)) offers.putIfAbsent(offer.text.lowercase(), offer)
        return offers.values.toList()
    }

    /** Whether the cursor is in an email address, where the usual words are of no use. */
    fun isInEmail(before: String) = before.takeLastWhile { !it.isWhitespace() }.indexOf('@') > 0

    /** How many characters at the end of [line] are the start of [detail]. */
    private fun typedPart(line: String, detail: Detail): Int {
        for (start in maxOf(0, line.length - detail.text.length)..<line.length) {
            if (start > 0 && !(line[start - 1].isWhitespace() || line[start - 1] in "(\"':,")) continue
            if (detail.text.startsWith(line.substring(start), ignoreCase = true)) return line.length - start
        }
        if (detail.kind != Detail.Kind.PHONE) return 0
        // the same number, but with other dashes
        val typed = line.takeLastWhile { it.isDigit() || it in "+-.() " }.trimStart()
        val digits = typed.filter { it.isDigit() }
        val number = detail.text.filter { it.isDigit() }
        return if (digits.isNotEmpty() && digits.length < number.length && number.startsWith(digits)) typed.length else 0
    }

    /** After "name@" the usual endings, first the ones this person uses. */
    private fun endings(line: String, box: BoxKind, known: List<Detail>): List<Offer> {
        if (!box.free && Detail.Kind.EMAIL !in box.asked) return emptyList()
        val word = line.takeLastWhile { !it.isWhitespace() }
        val at = word.indexOf('@')
        // an @ without anything before it mentions someone, and the app shows who
        if (at < 1 || at != word.lastIndexOf('@') || '/' in word) return emptyList()
        val name = word.substring(0, at).trimStart('(', '"', '\'', '<', ',', ':')
        if (name.isEmpty() || !name.last().isLetterOrDigit() && name.last() !in "_-+") return emptyList()
        val typed = word.substring(at + 1)
        val uses = HashMap<String, Int>()
        for (detail in known) if (detail.kind == Detail.Kind.EMAIL) uses.merge(detail.text.substringAfter('@').lowercase(), detail.uses, Int::plus)
        val all = uses.entries.sortedByDescending { it.value }.map { it.key } + ENDINGS
        if (all.any { it.equals(typed, ignoreCase = true) }) return emptyList()
        return all.distinct().filter { it.startsWith(typed, ignoreCase = true) }
            .map { Offer("$name@$it", name.length + 1 + typed.length, "@$it") }
    }
}

/** Follows the text of one box and tells which details were typed into it. Used from one thread. */
class DetailsInBox {
    private var box = BoxKind(emptySet(), false)
    private var before = emptySet<String>()
    private var latest = ""
    private var opened = ""

    /** What is already in the box wasn't typed now. */
    fun open(text: String, box: BoxKind) {
        this.box = box
        latest = text
        opened = text
        before = Details.find(text, box).map { it.first }.toSet()
    }

    /**
     * The box now holds [text]. [typed] is what was before the cursor just before that, which can be a few letters newer
     * than the last text seen here. Returns what was typed if the box is empty now, unless it was deleted [byHand].
     */
    fun see(text: String, typed: String, byHand: Boolean): List<Pair<String, Detail.Kind>> {
        if (text.isNotBlank()) {
            latest = text
            return emptyList()
        }
        val found = if (byHand) emptyList() else found(typed)
        open("", box)
        return found
    }

    /** What was typed, if it is only an account name. Asked before [leave]. */
    fun accountName(typed: String): String? {
        if (!box.free || latest == opened) return null
        return Details.accountName(if (typed.startsWith(latest)) typed else latest)
    }

    fun leave(typed: String): List<Pair<String, Detail.Kind>> = found(typed).also { open("", BoxKind(emptySet(), false)) }

    private fun found(typed: String): List<Pair<String, Detail.Kind>> {
        val all = (Details.find(latest, box) + Details.find(typed, box)).distinct()
        // "a@b.co" was only the way to "a@b.com"
        return all.filter { one -> one.first !in before && all.none { it !== one && it.first.length > one.first.length && it.first.startsWith(one.first) } }
    }
}
