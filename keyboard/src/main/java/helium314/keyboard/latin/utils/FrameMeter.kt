// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.View
import android.view.ViewGroup
import android.view.Window
import kotlin.math.roundToInt

/** How smoothly the keyboard really draws on this phone, for "Copy report". Android itself tells about every frame. */
class FrameMeter {
    private var last = 0L
    private var frames = 0
    private var late = 0
    private var slowest = 0L
    /** How often each frame rate was seen, by the time between two frames of one movement. */
    private val rates = sortedMapOf<Int, Int>()

    /** [vsync] is when the frame began, [took] how long it needed, and [allowed] how long it had. All in nanoseconds. */
    @Synchronized
    fun frame(vsync: Long, took: Long, allowed: Long) {
        frames++
        if (took > allowed) late++
        slowest = maxOf(slowest, took)
        val gap = vsync - last
        last = vsync
        // a longer gap is a rest, and tells nothing about the speed
        if (gap in 1..REST) {
            val rate = RATES.minBy { kotlin.math.abs(1_000_000_000.0 / it - gap) }
            rates[rate] = (rates[rate] ?: 0) + 1
        }
    }

    private var waits = 0
    private var waited = 0L
    private var longestWait = 0L

    /** The keys had to wait this long, in nanoseconds, for the words above them. */
    @Synchronized
    fun waited(time: Long) {
        waits++
        waited += time
        longestWait = maxOf(longestWait, time)
    }

    private fun waitSummary() =
        if (waits == 0) "" else ". Waited for words $waits times, ${"%.1f".format(java.util.Locale.US, waited / waits / 1e6)} ms each, longest ${longestWait / 1_000_000} ms"

    @Synchronized
    fun summary(): String {
        if (frames == 0) return "nothing drawn yet"
        val moving = rates.values.sum()
        val speeds = rates.entries.sortedByDescending { it.key }.filter { it.value * 100 >= moving }
            .joinToString { "${it.key} a second ${(100f * it.value / moving).roundToInt()}%" }.ifEmpty { "no movement yet" }
        return "$frames frames, $late late, slowest ${slowest / 1_000_000} ms. $speeds${waitSummary()}"
    }

    companion object {
        private const val REST = 60_000_000L
        private val RATES = listOf(120, 90, 60, 40, 30, 24, 20)
        /** The keyboard's own, since the app was started. */
        val keyboard = FrameMeter()
        /** What the screen offers and what it ran at when the keyboard was last open. */
        @Volatile var screen = ""

        fun follow(window: Window) {
            val thread = HandlerThread("FrameMeter", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
            window.addOnFrameMetricsAvailableListener({ _, metrics, _ ->
                // the first frame of a window builds everything, and nobody sees it move
                if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@addOnFrameMetricsAvailableListener
                val allowed = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 16_666_667L
                keyboard.frame(metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP), metrics.getMetric(FrameMetrics.TOTAL_DURATION), allowed)
            }, Handler(thread.looper))
        }

        /** Android 15 and up pick the screen's speed by what the moving views ask for, and no longer by the window alone. */
        fun askForFastest(view: View) {
            if (Build.VERSION.SDK_INT < 35) return
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            if (view is ViewGroup) for (i in 0 until view.childCount) askForFastest(view.getChildAt(i))
        }

        fun noteScreen(view: View) {
            val display = view.display ?: return
            val best = display.supportedModes.maxOf { it.refreshRate }
            screen = "${display.refreshRate.roundToInt()} of ${best.roundToInt()}"
        }
    }
}
