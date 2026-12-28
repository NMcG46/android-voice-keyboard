// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import java.util.Locale

/**
 * "hot" is a fine word for coffee and weather, but it is one key away from "got", and "I got some guys coming" must not
 * become "hot guys". So it only comes from the keyboard when the letters say so, and gives way to "got" where that is meant.
 */
object HotWord {
    private const val HOT = "hot"
    const val GOT = "got"

    /** Nobody writes "I hot" or "we've hot" */
    private val NEVER_BEFORE = "i we who i've we've you've they've".split(' ').toHashSet()
    private val HAVE = "have has had haven't hasn't he's she's".split(' ').toHashSet()

    /** People: "hot" is not what the keyboard should come up with before them. */
    private val PEOPLE = ("guy guys man men boy boys dude dudes bro bros brother brothers son sons dad dads kid kids girl girls woman women lady ladies " +
        "teen teens chick chicks babe mom moms daughter daughters sister sisters guy's man's").split(' ').toHashSet()

    /** Whether "hot" is only a guess: "got", "not" or "hit" was typed. "ho" and "hpt" may become it. */
    fun isWildGuess(typed: String, typedIsWord: Boolean, offered: String): Boolean {
        if (!offered.equals(HOT, true) || typed.equals(HOT, true)) return false
        return typed.isEmpty() || !typed.startsWith('h', true) || typedIsWord && !typed.equals("ho", true)
    }

    /** Whether [next] should not be offered after [before], unless it is being typed. */
    fun isBadNext(before: String?, next: String): Boolean =
        before.equals(HOT, true) && next.lowercase(Locale.ROOT) in PEOPLE

    /** Whether a typed "hot" is a slip for "got" */
    fun meansGot(before: String?, typed: String): Boolean =
        typed == HOT && simple(before) in NEVER_BEFORE

    /** Whether a swiped "hot" gives way to "got", with [isClose] if the swipe fits both about as well. */
    fun swipeMeansGot(before: String?, isClose: Boolean): Boolean =
        simple(before) in NEVER_BEFORE || isClose && simple(before) in HAVE

    private fun simple(word: String?) = word?.lowercase(Locale.ROOT)?.replace('\u2019', '\'')
}
