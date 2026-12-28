package com.voicerewriter.textproc

import com.kafkasl.phonewhisper.Cleanup
import org.junit.Assert.assertEquals
import org.junit.Test

class ExcitementTest {
    @Test fun `praise, thanks and delight get an exclamation point`() {
        for (s in listOf("Wow, nice job.", "Wow nice job.", "That's awesome.", "That’s awesome.", "Awesome.", "Wow.", "Nice job, Mark.", "Great work everyone.",
            "Oh wow, that's amazing.", "Yeah, that's great, thanks.", "Congratulations on the new house.", "Happy birthday, Mark.", "Happy birthday Mark.",
            "Thank you so much.", "Thank you so much for your hard work.", "I can't wait to see you.", "Can't wait.", "I'm so proud of you.", "Wow, you finished it already.",
            "What a great day.", "How cool is that.", "I love it.", "Good luck tomorrow.".replace(" tomorrow", " with the move"), "You did a great job.", "That's so cool.")) {
            assertEquals(s.dropLast(1) + "!", Excitement.add(s))
        }
        assertEquals("nice job!", Excitement.add("nice job"))
        assertEquals("That's awesome! See you at 3.5 miles.", Excitement.add("That's awesome. See you at 3.5 miles."))
        assertEquals("I got it done. Wow, nice job!\nCall me.", Excitement.add("I got it done. Wow, nice job.\nCall me."))
    }

    @Test fun `plain sentences keep their mark`() {
        for (s in listOf("See you at five.", "It was great.", "The job looks nice.", "That's awesome but I can't make it.", "That's not great.", "That's awesome, but I can't make it.",
            "Wow, that's terrible.", "Wow, that's too expensive.", "He said that's awesome.", "I can't wait any longer.", "I can't wait for him all day.", "Thanks.", "Thank you.",
            "Is that awesome?", "Awesome...", "That's fine.", "Okay.", "Good job market.", "If that's awesome.", "awesome", "Let's go.", "Oh no, not again.",
            "Look at awesome.com.", "A great idea needs time.", "The windows look great.", "Sorry, that's great.", "", ".", "Wow", "\n\n", "That's awesome!")) {
            assertEquals(s, Excitement.add(s))
        }
    }

    @Test fun `it works with and without Google, and a style note can turn it off`() {
        for (onPhone in listOf(true, false)) {
            assertEquals("Wow, nice job!", Cleanup.offline("um wow, nice job.", emptyList(), punctuate = onPhone))
            assertEquals("Wow, nice job.", Cleanup.offline("Wow, nice job.", emptyList(), punctuate = onPhone, style = "No exclamation points"))
        }
        assertEquals("That's awesome!", Cleanup.offline("that's awesome exclamation point", emptyList(), punctuate = true))
        assertEquals("That's awesome!", Cleanup.offline("That's awesome. Exclamation point.", emptyList()))
        assertEquals("We won!! See you there?", Cleanup.offline("We won, exclamation point, exclamation point. See you there question mark.", emptyList()))
        assertEquals("Add an exclamation point.", Cleanup.offline("Add an exclamation point.", emptyList()))
    }

    @Test fun `only marks change`() {
        val long = "word ".repeat(3000) + "nice job. That's awesome. "
        assertEquals(long.replace(rx("[.!]"), ""), Excitement.add(long).replace(rx("[.!]"), ""))
    }
}
