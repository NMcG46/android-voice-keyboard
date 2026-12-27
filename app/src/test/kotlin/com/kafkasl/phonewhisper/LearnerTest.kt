package com.kafkasl.phonewhisper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LearnerTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("learn", Context.MODE_PRIVATE)
    private fun fixes(before: String, after: String, said: String = before) = Learner.fixes(before, after, said).map { "${it.heard} > ${it.meant}" }

    @Test fun `a corrected name is found`() {
        assertEquals(listOf("zen trova > Zentrova"), fixes("I got it from zen trova today.", "I got it from Zentrova today."))
        assertEquals(listOf("fits with cair > Fixx with Care"), fixes("Call fits with cair at noon.", "Call Fixx with Care at noon."))
        assertEquals(listOf("jon > John"), fixes("I saw Jon there.", "I saw John there."))
        assertEquals(listOf("tirzepatide > tirzepatyde"), fixes("ask about tirzepatide", "ask about tirzepatyde"))
    }

    @Test fun `a change of wording is not a correction`() {
        assertTrue(fixes("See you on Tuesday.", "See you on Friday.").isEmpty())
        assertTrue(fixes("That works for me.", "That sounds great to me.").isEmpty())
        assertTrue(fixes("Can you call Maria today?", "Can you call Steven today?").isEmpty())
        assertTrue(fixes("I am here.", "I am here. See you soon").isEmpty())
        assertTrue(fixes("I went to the store.", "i went to the store.").isEmpty())
        assertTrue(fixes("we can meet at five and talk about the plan", "Thanks. Meeting Zorba in Fife, the plane leaves").isEmpty())
    }

    @Test fun `only dictated words count`() {
        assertTrue(fixes("Typed by hand zentrva. Then I spoke.", "Typed by hand Zentrova. Then I spoke.", "Then I spoke.").isEmpty())
    }

    @Test fun `names are used at once and plain words after a second fix`() {
        prefs.edit().clear().commit()
        assertTrue(Learner.learn(prefs, Learner.Fix("zen trova", "Zentrova")))
        assertFalse(Learner.learn(prefs, Learner.Fix("later", "ladder")))
        assertEquals(listOf("Zentrova"), Learner.entries(prefs).map { it.canonical })
        // The phone swaps a word by rule only once it is sure.
        assertTrue(Learner.entries(prefs).single().aliases.isEmpty())
        Learner.learn(prefs, Learner.Fix("zen trova", "Zentrova"))
        assertTrue(Learner.learn(prefs, Learner.Fix("later", "ladder")))
        assertEquals("I like Zentrova.", Cleanup.offline("I like zen trova.", DictationPrefs.words(prefs)))
        Learner.learn(prefs, Learner.Fix("ladder", "later"))
        Learner.forget(prefs, "Zentrova")
        assertEquals(listOf("later"), Learner.all(prefs).map { it.word })
    }

    @Test fun `deleting the message teaches nothing, wherever it is caught`() {
        val said = "Please call Zentrova now"
        for (left in said.length - 1 downTo 0) assertEquals("", fixes(said, said.take(left)).joinToString())
        var box = said
        val found = mutableListOf<Learner.Fix>()
        val w = FixWatcher({ box }, said, { 0L }) { found += it }
        while (box.isNotEmpty()) { w.check(); box = box.dropLast(1) }
        w.check()
        assertTrue(found.isEmpty())
    }

    @Test fun `the keyboard's fixes are learned, and not when learning is off`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val saved = context.getSharedPreferences(AppPrefs.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        var box = "Ask zen trova now "
        val watch = followFixes(context, "Ask zen trova now", { box })!!
        box = "Ask Zentrova now "
        watch.check()
        watch.finish()
        assertEquals(listOf("Zentrova"), Learner.all(saved).map { it.word })
        saved.edit().putBoolean(Learner.KEY_ON, false).commit()
        assertEquals(null, followFixes(context, "Ask zen trova now", { box }))
    }

    @Test fun `the box is watched until the message is sent`() {
        var box: String? = "Ask zen trova now"
        var now = 0L
        val found = mutableListOf<Learner.Fix>()
        fun watch() = FixWatcher({ box }, "Ask zen trova now", { now }) { found += it }
        val w = watch()
        assertTrue(w.check())
        box = "Ask Zen now"; assertTrue(w.check())
        box = "Ask Zentrova now"; assertTrue(w.check())
        assertTrue(found.isEmpty())
        box = ""; assertFalse(w.check())
        assertEquals(listOf(Learner.Fix("zen trova", "Zentrova")), found)
        box = "Ask zen trova now"; found.clear()
        val idle = watch()
        now += 60_000; assertFalse(idle.check())
        assertTrue(found.isEmpty())
    }
}
