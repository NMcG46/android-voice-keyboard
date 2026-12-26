package com.kafkasl.phonewhisper

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Where the live pill sits, in screen pixels. It wraps around a camera hole in the middle of the top edge.
 * Without one, as in landscape, it hangs from the middle of the top edge instead.
 */
class Island(val screenWidth: Int, hole: Rect?, dp: Float, wide: Boolean = false) {
    /** What the pill grows out of. */
    val seed: RectF
    val pill: RectF
    /** Centre of the mic. */
    val micX: Float
    val bars: RectF
    /** The edges of the space kept clear for the camera. */
    val gapLeft: Float
    val gapRight: Float
    val middleY get() = pill.centerY()

    init {
        val height = HEIGHT_DP * dp
        val centre = hole?.exactCenterX() ?: (screenWidth / 2f)
        val gap: Float
        if (hole != null) {
            // Some phones report the strip from the screen's edge down to the hole, so the hole is its lower end.
            val size = minOf(hole.width(), hole.height()).toFloat()
            val y = hole.bottom - size / 2
            seed = RectF(centre - size / 2, y - size / 2, centre + size / 2, y + size / 2)
            gap = size + 14 * dp
        } else {
            seed = RectF(centre - 22 * dp, -8 * dp, centre + 22 * dp, 0f)
            gap = 4 * dp
        }
        gapLeft = centre - gap / 2
        gapRight = centre + gap / 2
        val top = if (hole != null) maxOf(3 * dp, seed.centerY() - height / 2) else 6 * dp
        val side = (if (wide) WIDE_SIDE_DP else SIDE_DP) * dp
        val half = gap / 2 + side
        pill = RectF(centre - half, top, centre + half, top + height)
        micX = pill.left + height / 2 + 4 * dp
        bars = RectF(pill.right - side + 2 * dp, pill.centerY() - 13 * dp, pill.right - 18 * dp, pill.centerY() + 13 * dp)
    }

    companion object {
        const val HEIGHT_DP = 48
        private const val SIDE_DP = 82
        /** Room for a few words on each side. */
        private const val WIDE_SIDE_DP = 134

        fun of(context: Context, screenWidth: Int, wide: Boolean = false): Island {
            val dp = context.resources.displayMetrics.density
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            val cutout = display?.cutout
                ?: context.getSystemService(WindowManager::class.java).maximumWindowMetrics.windowInsets.displayCutout
            return Island(screenWidth, centreHole(cutout?.boundingRectTop, screenWidth, dp), dp, wide)
        }

        /** The camera hole, when it is small and in the middle. A wide notch or a corner hole doesn't fit a pill. */
        fun centreHole(cutout: Rect?, screenWidth: Int, dp: Float): Rect? = cutout?.takeIf {
            !it.isEmpty && abs(it.exactCenterX() - screenWidth / 2f) < screenWidth * 0.08f && it.width() < 72 * dp
        }
    }
}

/**
 * Glides the live mic from the bubble into a black pill that grows out of the camera hole, and back.
 * The mic is on one side of the camera and the live bars are on the other. The pill is also the one button:
 * a tap finishes, and swiping it away cancels. Everything is drawn in a layer over the whole screen that
 * touches fall through, and a clear window on top of the pill takes the taps.
 */
class OrbStage(
    private val context: Context,
    private val wm: WindowManager,
    private val onFinish: () -> Unit,
    private val onCancel: () -> Unit
) {
    private val dp = context.resources.displayMetrics.density
    private val size = (MIC_DP * OrbView.VIEW_TO_CORE * dp).toInt()
    private val orb = OrbView(context)
    private val bars = WaveView(context, 9, Look.WAVES_ON_BLACK)
    private val pill = PillView(context)
    private val stage = object : FrameLayout(context) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            // The phone was turned while talking, so the camera is somewhere else now.
            if (oldw != 0 && w != oldw && isStaying) post { if (isStaying) settle() }
        }
    }.apply {
        clipChildren = false
        val match = FrameLayout.LayoutParams.MATCH_PARENT
        addView(pill, FrameLayout.LayoutParams(match, match))
        addView(bars, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.START))
        addView(orb, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START))
        visibility = View.GONE
    }
    private val leftWords = words(Look.regular(context), 0xFFFFFFFF.toInt())
    private val rightWords = words(Look.strong(context), Look.WAVES_ON_BLACK.last())
    private val button = View(context).apply { visibility = View.GONE }
    /** True while the pill holds a few words instead of the bars. */
    private var saying = false

    private fun words(face: android.graphics.Typeface, color: Int) = TextView(context).apply {
        textSize = 13f
        typeface = face
        setTextColor(color)
        gravity = Gravity.CENTER
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        alpha = 0f
        stage.addView(this, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.START))
    }
    /** True from the start of the glide out until the glide back is over. */
    var isOut = false
        private set
    /** True while the mic is out and not already on its way home. */
    val isStaying get() = isOut && !returning
    private var returning = false
    private var homeX = 0f
    private var homeY = 0f
    private var island: Island? = null

    /** Where the bars read the sound from, or null while nothing is being recorded. Safe to set from any thread. */
    var meter: SoundMeter?
        get() = bars.meter
        set(value) { bars.meter = value }

    init {
        val still = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        wm.addView(button, params(1, 1, still))
        wm.addView(stage, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            still or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE))
        listenForTouches()
    }

    private fun params(width: Int, height: Int, flags: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; fromScreenEdge() }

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

    /** The mic and bars follow the finger, while the pill stays on the camera and fades. */
    private fun drag(dx: Float, dy: Float) {
        if (!isStaying) return
        orb.animate().cancel()
        orb.translationX = homeX + dx
        orb.translationY = homeY + dy
        bars.translationX = dx
        bars.translationY = dy
        val fade = 1 - (hypot(dx, dy) / (SWIPE_DP * 2 * dp)).coerceAtMost(0.7f)
        orb.alpha = fade
        bars.alpha = fade
    }

    /** Glides from the bubble, whose centre is at ([x], [y]) on screen, into the pill at the top. */
    fun goOut(x: Int, y: Int, bubblePx: Int) {
        val fresh = !isOut
        isOut = true
        returning = false
        meter = null
        bars.frames.reset()
        hurry(true)
        orb.animate().cancel()
        orb.thinking = false
        orb.alpha = 1f
        saying = false
        hideWords()
        stage.visibility = View.VISIBLE
        button.contentDescription = "Listening. Tap to finish, or swipe away to cancel."
        bars.animate().cancel()
        bars.alpha = 0f
        // The layer may start below the status bar, so measure where it really is before the first frame.
        stage.post {
            if (!isStaying) return@post
            val at = lay()
            // Starting again while it is on its way home turns it around from where it is.
            if (fresh) {
                orb.translationX = x - at[0] - size / 2f
                orb.translationY = y - at[1] - size / 2f
                orb.scaleX = bubblePx * OrbView.VIEW_TO_CORE / size
                orb.scaleY = orb.scaleX
            }
            glide(homeX, homeY, 1f) {}
            pill.grow(true)
            if (!saying) bars.animate().alpha(1f).setStartDelay(GLIDE_MS / 2).setDuration(220).start()
        }
        button.visibility = View.VISIBLE
    }

    /** Puts everything where this screen's camera is. Returns where the layer starts on screen. */
    private fun lay(): IntArray {
        val at = IntArray(2).also(stage::getLocationOnScreen)
        val width = stage.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val isle = Island.of(context, width, saying).also { island = it }
        homeX = isle.micX - at[0] - size / 2f
        homeY = isle.middleY - at[1] - size / 2f
        pill.show(isle, at)
        bars.translationX = 0f
        bars.translationY = 0f
        bars.layoutParams = FrameLayout.LayoutParams(isle.bars.width().toInt(), isle.bars.height().toInt(), Gravity.TOP or Gravity.START).apply {
            leftMargin = (isle.bars.left - at[0]).toInt()
            topMargin = (isle.bars.top - at[1]).toInt()
        }
        // The part that takes taps reaches a little past the pill, because the pill sits right at the edge.
        val extra = (TOUCH_EXTRA_DP * dp).toInt()
        val p = button.layoutParams as WindowManager.LayoutParams
        p.x = isle.pill.left.toInt() - extra
        p.y = 0
        p.width = isle.pill.width().toInt() + 2 * extra
        p.height = isle.pill.bottom.toInt() + extra
        wm.updateViewLayout(button, p)
        return at
    }

    private fun settle() {
        lay()
        orb.animate().cancel()
        orb.translationX = homeX
        orb.translationY = homeY
        orb.scaleX = 1f
        orb.scaleY = 1f
    }

    /** The screen runs at its fastest while the pill is out, and rests with it. */
    private fun hurry(on: Boolean) {
        val params = stage.layoutParams as? WindowManager.LayoutParams ?: return
        if (Smooth.set(context, params, on)) try { wm.updateViewLayout(stage, params) } catch (_: IllegalArgumentException) {}
    }

    /** How smoothly the bars moved while listening, for the report. */
    val frames get() = bars.frames.summary

    /** The voice part is over. The mic stays in the pill and its ring turns until the words are ready. */
    fun think() {
        orb.thinking = true
        meter = null
        button.contentDescription = "Finishing"
        bars.animate().cancel()
        bars.animate().alpha(0.35f).setStartDelay(0).setDuration(160).start()
    }

    /** Says a few words in the pill, on both sides of the camera. The mic must be out already. */
    fun hint(left: String, right: String) {
        saying = true
        orb.thinking = false
        meter = null
        leftWords.text = left
        rightWords.text = right
        button.contentDescription = "$left. $right."
        bars.animate().cancel()
        bars.alpha = 0f
        stage.post {
            if (!isStaying || !saying) return@post
            val at = lay()
            val isle = island ?: return@post
            val start = isle.micX + (MIC_DP / 2f + 6) * dp
            val end = isle.pill.right - 14 * dp
            place(leftWords, start - at[0], isle.gapLeft - at[0], isle.middleY - at[1])
            place(rightWords, isle.gapRight - at[0], end - at[0], isle.middleY - at[1])
            for (w in listOf(leftWords, rightWords)) w.animate().alpha(1f).setStartDelay(GLIDE_MS / 2).setDuration(200).start()
            glide(homeX, homeY, 1f) {}
            pill.grow(true)
        }
    }

    private fun place(words: TextView, from: Float, to: Float, middle: Float) {
        val half = 14 * dp
        words.layoutParams = FrameLayout.LayoutParams((to - from).toInt(), (2 * half).toInt(), Gravity.TOP or Gravity.START).apply {
            leftMargin = from.toInt()
            topMargin = (middle - half).toInt()
        }
    }

    private fun hideWords() = listOf(leftWords, rightWords).forEach { it.animate().cancel(); it.alpha = 0f }

    /** Glides back into the bubble, whose centre is at ([x], [y]) on screen, then calls [landed]. */
    fun goBack(x: Int, y: Int, bubblePx: Int, landed: () -> Unit) {
        if (!isStaying) return
        returning = true
        saying = false
        hideWords()
        button.visibility = View.GONE
        meter = null
        orb.alpha = 1f
        bars.animate().cancel()
        bars.animate().alpha(0f).setStartDelay(0).setDuration(120).start()
        pill.grow(false)
        val at = IntArray(2).also(stage::getLocationOnScreen)
        glide(x - at[0] - size / 2f, y - at[1] - size / 2f, bubblePx * OrbView.VIEW_TO_CORE / size) {
            isOut = false
            returning = false
            stage.visibility = View.GONE
            hurry(false)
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
            .setInterpolator(EASE).setDuration(GLIDE_MS).withLayer().withEndAction(end).start()
    }

    fun remove() {
        orb.animate().cancel()
        bars.animate().cancel()
        pill.stop()
        for (v in listOf(stage, button)) try { wm.removeView(v) } catch (_: Exception) {}
    }

    /** The black pill. It stretches between the camera hole and its full size. */
    private class PillView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
        private val from = RectF()
        private val to = RectF()
        private val now = RectF()
        private var open = 0f
        private var running: ValueAnimator? = null

        init { Smooth.view(this) }

        fun show(island: Island, at: IntArray) {
            from.set(island.seed); from.offset(-at[0].toFloat(), -at[1].toFloat())
            to.set(island.pill); to.offset(-at[0].toFloat(), -at[1].toFloat())
            invalidate()
        }

        fun grow(out: Boolean) {
            stop()
            val target = if (out) 1f else 0f
            if (!ValueAnimator.areAnimatorsEnabled()) { open = target; invalidate(); return }
            running = ValueAnimator.ofFloat(open, target).apply {
                // Opens as the mic arrives, with a slight bounce, and closes once the mic has left.
                startDelay = if (out) GLIDE_MS / 4 else 60L
                duration = if (out) GLIDE_MS else 260L
                interpolator = if (out) OvershootInterpolator(1.1f) else EASE
                addUpdateListener { open = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        fun stop() { running?.cancel(); running = null }

        override fun onDraw(canvas: Canvas) {
            if (open <= 0f) return
            fun between(a: Float, b: Float) = a + (b - a) * open
            now.set(between(from.left, to.left), between(from.top, to.top), between(from.right, to.right), between(from.bottom, to.bottom))
            val round = minOf(now.width(), now.height()) / 2
            canvas.drawRoundRect(now, round, round, paint)
        }
    }

    companion object {
        /** The mic's size inside the pill. */
        private const val MIC_DP = 36
        private const val SWIPE_DP = 72
        private const val TOUCH_EXTRA_DP = 10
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
