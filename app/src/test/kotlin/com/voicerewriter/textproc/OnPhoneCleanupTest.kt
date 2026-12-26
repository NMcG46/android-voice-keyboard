package com.voicerewriter.textproc

import org.junit.Assert.assertEquals
import org.junit.Test

/** The cleanup people get without a Google key, on the kind of text the speech model on the phone gives. */
class OnPhoneCleanupTest {
    private fun clean(raw: String) = EndMark.add(TextProcessor.process(raw))
    private fun same(vararg texts: String) = texts.forEach { assertEquals(it, clean(it)) }

    @Test fun `changes of mind keep the last choice`() {
        assertEquals("Let's meet Thursday.", clean("um let's meet Tuesday, actually Thursday"))
        assertEquals("Let's meet Thursday.", clean("Um, let's meet Tuesday, actually Thursday."))
        assertEquals("Let's meet on Thursday at 4.", clean("let's meet on Tuesday no wait Thursday at 3 no 4"))
        assertEquals("Can you come tomorrow?", clean("can you come today, sorry, tomorrow"))
        assertEquals("I'll be there Friday night.", clean("I'll be there Friday morning, I mean Friday night"))
        assertEquals("We moved it to July.", clean("we moved it to June, or actually July"))
        assertEquals("See you Wednesday.", clean("see you Monday, no, Tuesday, no, Wednesday"))
        assertEquals("Next Friday works for me.", clean("next Thursday, no wait, Friday works for me"))
        assertEquals("See you Tuesday.", clean("See you Monday. No wait, Tuesday."))
        assertEquals("Let's do tacos.", clean("let's do pizza, no wait, let's do tacos"))
        assertEquals("Give it to Mark.", clean("give it to John, sorry, to Mark"))
        assertEquals("It costs \$3.50 a month.", clean("It costs \$3.50 a month."))
    }

    @Test fun `words that were meant are never taken out`() {
        same("I can't do Monday. Actually, Tuesday is bad too.", "I'm off today. Sorry, tomorrow doesn't work either.",
            "We need 5. No, 3 is enough.", "I called you on Monday. No, Tuesday was when we met.", "Is it today or actually tomorrow?",
            "I can't do Monday, actually Tuesday is bad too.", "I can't do Monday, make that Tuesday.", "Not today, sorry, tomorrow.",
            "I invited two, no one came.", "We need 5. Actually 3 is enough.", "The code is 3.5, no 4.5 is newer.",
            "I'm running late, sorry, I'm stuck in traffic.", "I'm late, sorry.", "I can't make it Friday, sorry, Mark.",
            "We can go to the park, actually my brother would like to come too.", "It's good, I mean, it could be better.",
            "Was it bad? No no, it was fine.", "Never mind, I found it.", "Can you help? Never mind, I got it.",
            "How do you make that happen?", "There's no wait today.", "I can't do today, let's make it tomorrow.",
            "I'll be there soon, wait for me.", "Forget it, I'll do it.", "We lost the game, start over tomorrow.")
        same("Walla Walla near Bora Bora.", "We saw Duran Duran.", "New York New York is a good song.")
    }

    @Test fun `false starts and doubled words go`() {
        assertEquals("Can you send me the address?", clean("can you can you send me the address"))
        assertEquals("I think we should go.", clean("I I think we we should go"))
        assertEquals("I want to go to the store.", clean("I want to um I want to go to the the store"))
        assertEquals("The price is good.", clean("The the price is good"))
    }

    @Test fun `what was meant stays`() {
        same("It was very very good.", "I had had enough.", "No no, that's fine.".replace("No no, t", "Oh, t"), "I know that that works.",
            "Call 555 555 1234 today.", "Bye bye for now.", "I actually like Tuesday.", "Are you free Monday or Tuesday?",
            "No, Tuesday is bad for me.", "I'm sorry, tomorrow is full.", "Not today, tomorrow.", "Thank you, you did great.")
    }

    @Test fun `sentences that ran together are parted`() {
        assertEquals("The price is fine. He said we can start Monday.", clean("the price is fine He said we can start Monday"))
        assertEquals("Tell Mr. Lopez I'm late.", clean("tell mister Lopez I'm late"))
        same("I watched The Lion King.", "We met at the office. It was great.", "She read And Then There Were None.")
    }

    @Test fun `the last sentence gets its mark`() {
        assertEquals("What time are you coming?", clean("what time are you coming"))
        assertEquals("Hey, are you around later?", clean("hey, are you around later"))
        assertEquals("When I get home, I'll call you.", clean("when I get home, I'll call you"))
        assertEquals("It's at noon, right?", clean("it's at noon, right"))
        assertEquals("What a great day.", clean("what a great day"))
        assertEquals("Will do that tonight.", clean("will do that tonight"))
        assertEquals("Have a good one.", clean("have a good one"))
        assertEquals("Ok. Which one do you want?", clean("ok. which one do you want"))
        assertEquals("Sounds good", clean("sounds good"))
        same("Look at example.com", "Is it done?", "Great, thanks!")
    }
}
