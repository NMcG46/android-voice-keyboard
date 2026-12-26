package com.kafkasl.phonewhisper

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

/**
 * Finds the best resting place for the bubble on whatever keyboard is up: in the strip above the letters,
 * where keyboards have their own mic, or just above the keyboard and the message box when there is no strip.
 */
object KeyboardSpot {
    private const val MOST_NODES = 400
    /** Letter rows have at least this many keys, and toolbars have fewer. */
    private const val KEYS_IN_ROW = 9
    private const val ROW_TOLERANCE_DP = 8
    /** A strip shorter than this would leave the bubble on top of the first row of keys. */
    private const val LOWEST_STRIP_DP = 40
    private const val GAP_DP = 4
    private const val NEAR_DP = 120

    /** Everything in the keyboard that is about the size of a key. Slow, so not for the main thread. */
    fun keysOf(root: AccessibilityNodeInfo?, dp: Float, screenWidth: Int): List<Rect> {
        val found = mutableListOf<Rect>()
        val waiting = ArrayDeque(listOfNotNull(root))
        var seen = 0
        while (waiting.isNotEmpty() && seen++ < MOST_NODES) {
            val node = waiting.removeFirst()
            val box = Rect().also(node::getBoundsInScreen)
            if (node.childCount == 0) {
                if (box.height() > 20 * dp && box.height() < 90 * dp && box.width() > 12 * dp && box.width() < screenWidth / 4) found += box
            } else for (i in 0 until node.childCount) node.getChild(i)?.let(waiting::addLast)
        }
        return found
    }

    /** Top of the first row of keys, or null when the keyboard doesn't say where its keys are. */
    fun firstRow(keys: List<Rect>, dp: Float): Int? = keys
        .filter { key -> keys.count { abs(it.centerY() - key.centerY()) < ROW_TOLERANCE_DP * dp } >= KEYS_IN_ROW }
        .minOfOrNull { it.top }

    /**
     * How far below the keyboard's top edge a bubble of [size] should start. Negative is above it.
     * [firstRow] is where the keys begin, and [box] is the message box.
     */
    fun offset(top: Int, firstRow: Int?, box: Rect?, size: Int, dp: Float): Int {
        val lowest = dp.toInt()
        if (firstRow == null) return lowest
        val strip = firstRow - top
        if (strip >= LOWEST_STRIP_DP * dp) return minOf((strip - size) / 2, lowest)
        // The message box usually sits right on the keyboard, with the send button beside it.
        val edge = box?.takeIf { it.top < top && it.bottom > top - NEAR_DP * dp }?.top ?: top
        return edge - top - size - (GAP_DP * dp).toInt()
    }
}
