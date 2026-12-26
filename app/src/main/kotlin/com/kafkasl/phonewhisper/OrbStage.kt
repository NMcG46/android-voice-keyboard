package com.kafkasl.phonewhisper

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Moves the live mic between the bubble and the top corner. In the corner it is the one button there is: a tap
 * finishes, and swiping it away cancels. Bars beside it move with the voice.
 *
 * The mic glides inside a see-through layer that never takes touches, which stays smooth. The pill behind it
 * is a small window of its own and takes them instead.
 */
class OrbStage(
    private val context: Context,
    private val wm: WindowManager,
    private val onFinish: () -> Unit,
    private val onCancel: () -> Unit
) {
    private val dp = context.resources.displayMetrics.density
    private val size = (ORB_DP * dp).toInt()
    private val pillWidth = (PILL_DP * dp).toInt()
    private val orb = OrbView(context)
    private val stage = FrameLayout(context).apply {
        clipChildren = false
        addView(orb, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START))
        visibility = View.GONE
    }
    private val bars = WaveView(context, 9)
    private val label = TextView(context).apply {
        textSize = 12.5f
        setTextColor(Look.INK)
        typeface = Look.strong(context)
        maxLines = 1
        gravity = Gravity.CENTER
    }
    private val inside = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(bars, LinearLayout.LayoutParams((64 * dp).toInt(), (22 * dp).toInt()))
        addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (2 * dp).toInt() })
    }
    private val pill = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = PILL_HEIGHT_DP / 2f * dp
            setColor(Look.CARD)
            setStroke((1 * dp).toInt(), Look.LINE)
        }
        elevation = 3 * dp
    }
    private val button = FrameLayout(context).apply {
        contentDescription = "Listening. Tap to finish, or swipe away to cancel."
        visibility = View.GONE
        addView(pill)
    }
    /** True from the start of the glide out until the glide back is over. */
    var isOut = false
        private set
    /** True while the mic is out and not already on its way home. */
    val isStaying get() = isOut && !returning
    private var returning = false
    private var homeX = 0f
    private var homeY = 0f

    /** Where the bars read the sound from, or null while nothing is being recorded. Safe to set from any thread. */
    var meter: SoundMeter?
        get() = bars.meter
        set(value) { bars.meter = value }

    /** True while a voice is being heard. Safe to set from any thread. */
    @Volatile var hearing = false
        set(value) {
            if (field == value) return
            field = value
            label.post(::refreshLabel)
        }

    init {
        val still = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        wm.addView(button, params(pillWidth, size, still))
        wm.addView(stage, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            still or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN))
        listenForTouches()
    }

    private fun params(width: Int, height: Int, flags: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; fromScreenEdge() }

    private fun refreshLabel() {
        label.text = if (orb.thinking) "Finishing" else if (hearing) "Hearing you" else "Listening"
        bars.alpha = if (orb.thinking) 0.35f else 1f
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun listenForTouches() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        button.setOnClickListener { if (!orb.thinking) onFinish() }
        button.setOnTouchListener { v, ev ->
            val dx = ev.rawX - downX
            val dy = ev.rawY - downY
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY }
                MotionEvent.ACTION_MOVE -> if (hypot(dx, dy) > slop) drag(dx, dy)
                MotionEvent.ACTION_UP -> when {
                    hypot(dx, dy) <= slop -> v.performClick()
                    maxOf(abs(dx), abs(dy)) > SWIPE_DP * dp -> { drag(0f, 0f); onCancel() }
                    else -> drag(0f, 0f)
                }
                MotionEvent.ACTION_CANCEL -> drag(0f, 0f)
            }
            true
        }
    }

    private fun drag(dx: Float, dy: Float) {
        if (!isStaying) return
        orb.animate().cancel()
        orb.translationX = homeX + dx
        orb.translationY = homeY + dy
        pill.translationX = dx
        pill.translationY = dy
        val fade = 1 - (hypot(dx, dy) / (SWIPE_DP * 2 * dp)).coerceAtMost(0.7f)
        orb.alpha = fade
        pill.alpha = fade
    }

    /** Glides from the bubble, whose centre is at ([x], [y]) on screen, to the corner on the [left] or right. */
    fun goOut(x: Int, y: Int, bubblePx: Int, left: Boolean, top: Int, screenWidth: Int) {
        val fresh = !isOut
        isOut = true
        returning = false
        hearing = false
        meter = null
        val cornerX = if (left) 0 else screenWidth - size
        val small = bubblePx * OrbView.VIEW_TO_CORE / size
        orb.animate().cancel()
        orb.thinking = false
        orb.alpha = 1f
        refreshLabel()
        stage.visibility = View.VISIBLE
        layOutPill(left)
        place(button, if (left) 0 else screenWidth - pillWidth, top)
        // The layer may start below the status bar, so measure where it really is before the first frame.
        stage.post {
            if (!isStaying) return@post
            val at = IntArray(2).also(stage::getLocationOnScreen)
            // Starting again while it is on its way home turns it around from where it is.
            if (fresh) {
                orb.translationX = x - at[0] - size / 2f
                orb.translationY = y - at[1] - size / 2f
                orb.scaleX = small
                orb.scaleY = small
            }
            homeX = (cornerX - at[0]).toFloat()
            homeY = (top - at[1]).toFloat()
            glide(homeX, homeY, 1f) {}
        }
        button.visibility = View.VISIBLE
        pill.translationY = 0f
        pill.alpha = 0f
        // Unrolls from behind the mic as it arrives.
        pill.pivotX = if (left) size / 2f else pillWidth - size / 2f
        pill.scaleX = 0.4f
        pill.translationX = 0f
        pill.animate().alpha(1f).scaleX(1f).setInterpolator(EASE).setStartDelay(GLIDE_MS / 2).setDuration(260).start()
    }

    private fun layOutPill(left: Boolean) {
        val edge = ((ORB_DP - PILL_HEIGHT_DP) / 2f * dp).toInt()
        pill.layoutParams = FrameLayout.LayoutParams(pillWidth - edge, (PILL_HEIGHT_DP * dp).toInt(),
            Gravity.CENTER_VERTICAL or if (left) Gravity.END else Gravity.START)
        val room = (PILL_HEIGHT_DP * dp).toInt()
        val padding = (12 * dp).toInt()
        (inside.parent as? FrameLayout)?.removeView(inside)
        pill.addView(inside, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            leftMargin = if (left) room else padding
            rightMargin = if (left) padding else room
        })
    }

    /** The voice part is over. The mic stays in the corner and turns its colors until the words are ready. */
    fun think() {
        orb.thinking = true
        meter = null
        refreshLabel()
    }

    /** Glides back into the bubble, whose centre is at ([x], [y]) on screen, then calls [landed]. */
    fun goBack(x: Int, y: Int, bubblePx: Int, landed: () -> Unit) {
        if (!isStaying) return
        returning = true
        pill.animate().cancel()
        button.visibility = View.GONE
        meter = null
        orb.alpha = 1f
        val at = IntArray(2).also(stage::getLocationOnScreen)
        glide(x - at[0] - size / 2f, y - at[1] - size / 2f, bubblePx * OrbView.VIEW_TO_CORE / size) {
            isOut = false
            returning = false
            stage.visibility = View.GONE
            landed()
        }
    }

    private fun glide(x: Float, y: Float, scale: Float, end: () -> Unit) {
        orb.animate().cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            orb.translationX = x
            orb.translationY = y
            orb.scaleX = scale
            orb.scaleY = scale
            return end()
        }
        orb.animate().translationX(x).translationY(y).scaleX(scale).scaleY(scale)
            .setInterpolator(EASE).setDuration(GLIDE_MS).withEndAction(end).start()
    }

    private fun place(view: View, x: Int, y: Int) {
        val p = view.layoutParams as WindowManager.LayoutParams
        p.x = x
        p.y = y
        wm.updateViewLayout(view, p)
    }

    fun remove() {
        orb.animate().cancel()
        for (v in listOf(stage, button)) try { wm.removeView(v) } catch (_: Exception) {}
    }

    companion object {
        const val ORB_DP = 92
        private const val PILL_HEIGHT_DP = 58
        private const val PILL_DP = 172
        private const val SWIPE_DP = 48
        const val GLIDE_MS = 420L
        /** Leaves quickly and settles gently. */
        private val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}

/**
 * Counts a window's position from the very top of the screen. Without this, Android counts from below the
 * status bar for some windows and not for others, so two that belong together end up apart.
 */
internal fun WindowManager.LayoutParams.fromScreenEdge() {
    fitInsetsTypes = 0
    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
}
