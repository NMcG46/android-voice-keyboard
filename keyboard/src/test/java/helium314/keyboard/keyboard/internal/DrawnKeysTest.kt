// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal

import android.graphics.Canvas
import android.graphics.RenderNode
import helium314.keyboard.keyboard.Key
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawnKeysTest {
    private fun key(label: String, icon: String? = null, code: Int = label[0].code) =
        Key(label, icon, code, null, null, 0, Key.BACKGROUND_TYPE_NORMAL, code, 0, 10, 10, 0, 0)

    private val a = key("a")
    private val b = key("b")
    private val c = key("c")
    private val space = key(" ")
    private val shift = key("s", "shift_key", -11)
    private val keyboard = listOf(a, b, c)
    private val drawnKeys = DrawnKeys()

    private fun redrawn(keys: List<Key> = keyboard, changed: Set<Key> = emptySet(), look: Any = 1): List<Key> {
        val result = mutableListOf<Key>()
        val view = RenderNode("view").apply { setPosition(0, 0, 100, 50) }
        val canvas = view.beginRecording(100, 50)
        drawnKeys.draw(canvas, 100, 50, keys, changed, look) { key, keyCanvas: Canvas ->
            keyCanvas.drawColor(0)
            result.add(key)
        }
        view.endRecording()
        return result
    }

    @Test fun `only the pressed key is drawn again`() {
        assertEquals(keyboard, redrawn())
        b.onPressed()
        assertEquals(listOf(b), redrawn(changed = setOf(b)))
        b.onReleased()
        assertEquals(listOf(b), redrawn(changed = setOf(b)))
        assertEquals(emptyList(), redrawn())
    }

    @Test fun `a key that changed without telling is still drawn again`() {
        redrawn()
        a.onPressed()
        c.isLocked = true
        assertEquals(listOf(a, c), redrawn(changed = setOf(b)).filter { it != b })
    }

    @Test fun `another look or other keys draw everything again`() {
        redrawn()
        assertEquals(keyboard, redrawn(look = 2))
        assertEquals(listOf(b, a), redrawn(keys = listOf(b, a), look = 2))
    }

    @Test fun `icons and the space bar are always drawn again`() {
        val keys = listOf(a, shift, space)
        redrawn(keys)
        assertEquals(listOf(shift, space), redrawn(keys))
    }
}
