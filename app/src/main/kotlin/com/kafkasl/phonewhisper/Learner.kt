package com.kafkasl.phonewhisper

import android.content.SharedPreferences
import com.voicerewriter.textproc.VocabCorrector
import com.voicerewriter.textproc.VocabEntry
import org.json.JSONArray
import org.json.JSONObject

/**
 * Learns names and terms from the person's own fixes. When a dictated word is changed to one that sounds like
 * it, the new spelling is remembered. A change of wording is not a fix and is ignored. Only the word pairs are
 * kept, on this phone.
 */
object Learner {
    const val KEY = "learned_words"
    const val KEY_ON = "learn_from_fixes"
    private const val MOST = 100
    /** After this many equal fixes the phone's own cleanup swaps the word too. Once could be a one-off. */
    private const val SURE = 2

    data class Fix(val heard: String, val meant: String)
    data class Learned(val word: String, val heard: Map<String, Int>) {
        val times get() = heard.values.sum()
    }

    fun isOn(prefs: SharedPreferences) = prefs.getBoolean(KEY_ON, true)

    // --- Finding fixes ---

    private class Token(val text: String, val startsSentence: Boolean)

    private val word = Regex("[\\p{L}\\p{N}]+(?:['\\u2019&-][\\p{L}\\p{N}]+)*")

    private fun tokens(text: String) = word.findAll(text).map { m ->
        val before = text.substring(0, m.range.first).trimEnd()
        Token(m.value, before.isEmpty() || before.last() in ".?!:\n" || text.substring(before.length, m.range.first).contains('\n'))
    }.toList()

    /** The fixes made between [before], which holds the dictated [said], and [after]. */
    fun fixes(before: String, after: String, said: String): List<Fix> {
        val old = tokens(before)
        val new = tokens(after)
        if (old.isEmpty() || new.isEmpty() || old.size > 400 || new.size > 400) return emptyList()
        // Deleting from the end can stop in the middle of a name, as in "Call Amwa".
        if (before.startsWith(after.trimEnd())) return emptyList()
        val at = before.lastIndexOf(said.trim())
        if (at < 0) return emptyList()
        val first = tokens(before.substring(0, at)).size
        val dictated = first until first + tokens(said).size

        val runs = join(changes(old, new), new)
        val touched = runs.sumOf { maxOf(it.old.count(), it.new.count()) }
        // Many changes at once mean the message was rewritten, not corrected.
        if (runs.size > 3 || touched > maxOf(3, old.size / 3)) return emptyList()
        return runs.mapNotNull { run ->
            if (run.old.isEmpty() || run.new.isEmpty() || run.old.count() > 4 || run.new.count() > 4) return@mapNotNull null
            if (run.old.first !in dictated || run.old.last !in dictated) return@mapNotNull null
            val heard = run.old.joinToString(" ") { old[it].text }
            val meant = run.new.joinToString(" ") { new[it].text }
            val named = run.new.any { i ->
                val t = new[i]
                t.text.drop(1).any(Char::isUpperCase) || t.text.first().isUpperCase() && !t.startsSentence
            }
            if (meant.length < 3 || !named && heard.equals(meant, true) || !soundsAlike(heard, meant)) null
            else Fix(heard.lowercase(), meant)
        }
    }

    private class Run(val old: IntRange, val new: IntRange)

    /** What changed, as runs of words, from the longest shared sequence. */
    private fun changes(old: List<Token>, new: List<Token>): List<Run> {
        val best = Array(old.size + 1) { IntArray(new.size + 1) }
        for (i in old.indices.reversed()) for (j in new.indices.reversed()) {
            best[i][j] = if (old[i].text == new[j].text) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
        }
        val runs = mutableListOf<Run>()
        var i = 0
        var j = 0
        while (i < old.size || j < new.size) {
            val fromI = i
            val fromJ = j
            while (i < old.size || j < new.size) {
                if (i < old.size && j < new.size && old[i].text == new[j].text) break
                if (j >= new.size || i < old.size && best[i + 1][j] >= best[i][j + 1]) i++ else j++
            }
            if (i > fromI || j > fromJ) runs += Run(fromI until i, fromJ until j)
            while (i < old.size && j < new.size && old[i].text == new[j].text) { i++; j++ }
        }
        return runs
    }

    /** One name can hold a small word that was right all along, as in a company called "Fix with Care". */
    private fun join(runs: List<Run>, new: List<Token>): List<Run> {
        val out = mutableListOf<Run>()
        for (run in runs) {
            val last = out.lastOrNull()
            val gap = if (last == null) 9 else run.new.first - last.new.last - 1
            if (last != null && gap == 1 && !last.new.isEmpty() && !run.new.isEmpty() &&
                new[last.new.last].text.first().isUpperCase() && new[run.new.first].text.first().isUpperCase()) {
                out[out.size - 1] = Run(last.old.first..run.old.last, last.new.first..run.new.last)
            } else out += run
        }
        return out
    }

    internal fun soundsAlike(a: String, b: String): Boolean {
        val x = a.lowercase().filter(Char::isLetterOrDigit)
        val y = b.lowercase().filter(Char::isLetterOrDigit)
        if (x.isEmpty() || y.isEmpty()) return false
        val apart = Faithful.distance(x, y)
        val longest = maxOf(x.length, y.length)
        return apart <= longest / 3 ||
            apart <= longest * 0.55 && VocabCorrector.soundex(x).take(3) == VocabCorrector.soundex(y).take(3)
    }

    // --- What has been learned ---

    @Synchronized fun all(prefs: SharedPreferences): List<Learned> = try {
        val saved = JSONArray(prefs.getString(KEY, "[]"))
        (0 until saved.length()).map { i ->
            val o = saved.getJSONObject(i)
            val heard = o.getJSONObject("heard")
            Learned(o.getString("word"), heard.keys().asSequence().associateWith { heard.getInt(it) })
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun save(prefs: SharedPreferences, words: List<Learned>) {
        val out = JSONArray()
        for (w in words.takeLast(MOST)) out.put(JSONObject().put("word", w.word).put("heard", JSONObject(w.heard)))
        prefs.edit().putString(KEY, out.toString()).apply()
    }

    /** Remembers [fix]. Returns true when the word is now in use, which for a plain word takes a second time. */
    @Synchronized fun learn(prefs: SharedPreferences, fix: Fix): Boolean {
        val words = all(prefs).toMutableList()
        // Changing a learned word back means it was wrong.
        words.removeAll { it.word.equals(fix.heard, true) }
        val known = words.firstOrNull { it.word == fix.meant }
        words.remove(known)
        val heard = known?.heard.orEmpty()
        val now = Learned(fix.meant, heard + (fix.heard to (heard[fix.heard] ?: 0) + 1))
        save(prefs, words + now)
        return inUse(now)
    }

    @Synchronized fun forget(prefs: SharedPreferences, word: String) = save(prefs, all(prefs).filterNot { it.word == word })

    fun inUse(w: Learned) = w.word.any(Char::isUpperCase) || w.times >= SURE

    fun entries(prefs: SharedPreferences): List<VocabEntry> = all(prefs).filter(::inUse).map { w ->
        VocabEntry(w.word, w.heard.filter { (heard, times) -> times >= SURE && !heard.equals(w.word, true) }.keys.toList())
    }
}

/**
 * Watches one message box after dictation, until it is sent, left or untouched for a while, and reports the
 * fixes made in it. Polls slowly, so it adds no work to other apps' typing.
 */
class FixWatcher(
    private val read: () -> String?,
    private val said: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onFixes: (List<Learner.Fix>) -> Unit
) {
    private val before = read().orEmpty()
    private var latest = before
    private var quietSince = clock()
    private var over = before.isEmpty()

    /** Call about once a second. Returns false once there is nothing left to watch. */
    fun check(): Boolean {
        if (over) return false
        val now = read()
        // Sent, or no longer on screen.
        if (now == null || now.length < latest.length / 3) { finish(); return false }
        if (now != latest) { latest = now; quietSince = clock() }
        if (clock() - quietSince > QUIET_MS) { finish(); return false }
        return true
    }

    fun finish() {
        if (over) return
        over = true
        if (latest != before) Learner.fixes(before, latest, said).takeIf { it.isNotEmpty() }?.let(onFixes)
    }

    private companion object { const val QUIET_MS = 40_000L }
}
