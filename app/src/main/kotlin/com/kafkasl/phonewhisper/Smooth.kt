package com.kafkasl.phonewhisper

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.View
import android.view.WindowManager

/** Asks for the screen's fastest speed while something moves. Android otherwise often keeps small windows at 60. */
object Smooth {
    /** The fastest mode at the resolution in use, or 0 when the screen has only one speed. */
    private fun fastestMode(context: Context): Int {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return 0
        return fastest(display.mode, display.supportedModes.toList()) { Triple(it.physicalWidth, it.physicalHeight, it.refreshRate) }
            ?.modeId ?: 0
    }

    internal fun <T> fastest(now: T, all: List<T>, about: (T) -> Triple<Int, Int, Float>): T? {
        val (w, h, _) = about(now)
        val same = all.filter { about(it).let { m -> m.first == w && m.second == h } }
        return same.maxByOrNull { about(it).third }?.takeIf { best -> same.any { about(it).third < about(best).third } }
    }

    /** True when [params] changed and the window needs an update. Turn it off at rest, to save the battery. */
    fun set(context: Context, params: WindowManager.LayoutParams, on: Boolean): Boolean {
        val mode = if (on) fastestMode(context) else 0
        if (params.preferredDisplayModeId == mode) return false
        params.preferredDisplayModeId = mode
        return true
    }

    /** For one of the app's own screens. It only counts while that screen is in view. */
    fun screen(activity: Activity) {
        val params = activity.window.attributes
        if (set(activity, params, true)) activity.window.attributes = params
    }

    /** Newer phones pick the speed from what each moving view asks for. */
    fun view(view: View) {
        if (Build.VERSION.SDK_INT >= 35) view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
    }
}

/** Counts the frames of an animation that draws all the time, to see how smooth it really was on a phone. */
class FrameCount {
    private var first = 0L
    private var last = 0L
    private var frames = 0
    private var late = 0
    private var longest = 0L

    fun frame(nanos: Long) {
        if (frames++ == 0) first = nanos else {
            val gap = nanos - last
            longest = maxOf(longest, gap)
            if (gap > 20_000_000) late++
        }
        last = nanos
    }

    fun reset() { first = 0; last = 0; frames = 0; late = 0; longest = 0 }

    val summary get() = if (frames < 2 || last == first) "no frames"
        else "${(frames - 1) * 1_000_000_000L / (last - first)} frames a second, $late late, longest gap ${longest / 1_000_000} ms"
}
