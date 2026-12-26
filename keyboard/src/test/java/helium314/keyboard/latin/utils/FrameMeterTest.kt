// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import org.junit.Test
import kotlin.test.assertEquals

class FrameMeterTest {
    @Test fun `counts late frames and the real speed of a movement`() {
        val meter = FrameMeter()
        assertEquals("nothing drawn yet", meter.summary())
        var at = 1_000_000_000L
        repeat(76) { meter.frame(at, 5_000_000, 8_333_333); at += 8_333_333 }
        at += 3_000_000_000 // a rest is not a slow frame
        repeat(26) { meter.frame(at, if (it == 0) 21_000_000 else 5_000_000, 8_333_333); at += 16_666_667 }
        assertEquals("102 frames, 1 late, slowest 21 ms. 120 a second 75%, 60 a second 25%", meter.summary())
    }

    @Test fun `time spent waiting for words is told`() {
        val meter = FrameMeter()
        meter.frame(1, 1, 2)
        meter.waited(4_000_000)
        meter.waited(9_000_000)
        kotlin.test.assertTrue(meter.summary().endsWith("Waited for words 2 times, 6.5 ms each, longest 9 ms"), meter.summary())
    }
}
