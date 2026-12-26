// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.sound

import helium314.keyboard.latin.sound.ClickSpeedTest.Result
import helium314.keyboard.latin.sound.KeyClick.Way
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClickSpeedTestTest {
    /** A second in a room with a hum, with a click [after] ms after the half second. */
    private fun room(after: Int?, loud: Double = 3000.0): ShortArray {
        val random = Random(1)
        val click = after?.let { (500 + it) * 48 }
        return ShortArray(48000) { i ->
            var sample = 400 * sin(2 * PI * 120 * i / 48000) + random.nextInt(-15, 16)
            if (click != null && i >= click) sample += loud * sin(2 * PI * 2300 * (i - click) / 48000) * exp(-(i - click) / 100.0)
            sample.toInt().toShort()
        }
    }

    @Test fun `hears when the click comes`() {
        for (after in listOf(0, 12, 47, 180, 330)) {
            val heard = ClickSpeedTest.onset(room(after), 24000)!!
            assertTrue(heard in after - 1..after + 1, "$after heard at $heard")
        }
    }

    @Test fun `a quiet room is no click`() = assertNull(ClickSpeedTest.onset(room(null), 24000))

    @Test fun `too close to the end can't be told`() = assertNull(ClickSpeedTest.onset(room(20), 40000))

    @Test fun `changes the way only when it is worth it`() {
        fun of(system: Int?, game: Int?, android: Int? = 1) =
            listOf(Result(Way.SYSTEM, system, null), Result(Way.GAME, game, null), Result(Way.ANDROID, android, null))
        assertEquals(Way.SYSTEM, ClickSpeedTest.best(of(40, 35)))
        assertEquals(Way.GAME, ClickSpeedTest.best(of(140, 35)))
        assertEquals(Way.GAME, ClickSpeedTest.best(of(null, 35)))
        assertNull(ClickSpeedTest.best(of(null, null)))
    }

    @Test fun `keys are as loud in every way`() {
        assertEquals(1f, KeyClick.gainFor(-10f, -10f))
        assertEquals(0.5f, KeyClick.gainFor(-16f, -10f), 0.01f)
        assertEquals(1f, KeyClick.gainFor(-10f, -16f)) // can't be made louder than it is
        assertEquals(-1f, KeyClick.gainFor(-10f, -40f)) // media is turned down, so that way is not used
        assertEquals(0f, KeyClick.gainFor(-758f, -10f)) // System is off
    }

    @Test fun `a sound file says what it holds`() {
        val file = ClickPool.wav(shortArrayOf(1, 2, 3))
        assertEquals(50, file.size)
        assertEquals("RIFF", String(file, 0, 4))
        assertEquals(6, file[40].toInt())
    }
}
