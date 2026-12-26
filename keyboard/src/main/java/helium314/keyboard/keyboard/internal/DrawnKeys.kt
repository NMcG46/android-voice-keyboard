// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal

import android.graphics.Canvas
import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi
import helium314.keyboard.keyboard.Key
import helium314.keyboard.latin.common.Constants

/**
 * Remembers how each key was drawn, so that pressing a key draws that key again and not the whole keyboard.
 * Android redraws a view as a whole, and that was the most expensive part of a key press.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class DrawnKeys {
    private class Drawn(val key: Key, val node: RenderNode) { var state = -1 }

    private var drawn = emptyList<Drawn>()
    private var look: Any? = null

    /**
     * Draws all [keys] on [canvas], calling [drawKey] only for keys that are in [changed] or look different now.
     * When [look] is not equal to the one of the last call, every key is drawn again.
     */
    fun draw(
        canvas: Canvas, width: Int, height: Int, keys: List<Key>, changed: Set<Key>, look: Any, drawKey: (Key, Canvas) -> Unit
    ) {
        val sameKeys = drawn.size == keys.size && drawn.indices.all { drawn[it].key === keys[it] }
        if (!sameKeys) drawn = keys.map { Drawn(it, RenderNode("key").apply { clipToBounds = false }) }
        val all = !sameKeys || look != this.look
        this.look = look
        for (entry in drawn) {
            val key = entry.key
            val state = stateOf(key)
            if (all || state != entry.state || alwaysDrawn(key) || key in changed || !entry.node.hasDisplayList()) {
                entry.state = state
                entry.node.setPosition(0, 0, width, height)
                val keyCanvas = entry.node.beginRecording(width, height)
                try {
                    drawKey(key, keyCanvas)
                } finally {
                    entry.node.endRecording()
                }
            }
            canvas.drawRenderNode(entry.node)
        }
    }

    companion object {
        fun stateOf(key: Key): Int =
            (if (key.isPressed) 1 else 0) or (if (key.isLocked) 2 else 0) or (if (key.isEnabled) 4 else 0)

        /** Icons are shared with popups, which color them differently, and the space bar has its own text and fading. */
        fun alwaysDrawn(key: Key): Boolean = key.iconName != null || key.code == Constants.CODE_SPACE
    }
}
