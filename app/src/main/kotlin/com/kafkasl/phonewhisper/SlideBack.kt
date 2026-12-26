package com.kafkasl.phonewhisper

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

/**
 * Pages in layers. Going forward lays a new page over the old one. Going back slides the page off to the right
 * with the finger, and the page it covered is there underneath, moving a little slower and in a light shade.
 */
class SlideBack(ctx: Context) : FrameLayout(ctx) {
    /** Draws the page underneath as a drag starts. Null when there is nowhere to go back to. */
    var before: () -> View? = { null }
    /** The page on top has been slid away, and the one from [before] is the page now. */
    var wentBack: () -> Unit = {}

    /** The page in view, or the one that is on its way in. */
    var page: View? = null
        private set
    private var above: View? = null
    private var below: View? = null
    private var x = 0f
    private var spring: SpringAnimation? = null
    private var atEnd: () -> Unit = {}
    private var dragging = false

    private val shade = Paint()
    private val edge = Paint()
    private val edgeWidth = 18 * resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var speed: VelocityTracker? = null

    init {
        edge.shader = LinearGradient(0f, 0f, edgeWidth, 0f, 0, 0x33000000, Shader.TileMode.CLAMP)
    }

    /** Puts [view] up at once. */
    fun set(view: View) {
        finish()
        removeAllViews()
        addView(view)
        page = view
    }

    fun forward(view: View) {
        finish()
        val old = page
        page = view
        if (old == null || width == 0 || !ValueAnimator.areAnimatorsEnabled()) return set(view)
        layer(view, old)
        addView(view)
        move(width.toFloat())
        settle(0f, 0f) { removeView(old) }
    }

    /** Goes back without a finger, from the arrow or the back button. */
    fun back() {
        if (!dragging && !start()) return
        dragging = false
        letGo(true, 0f)
    }

    /** True when a page can be slid away. The caller then sends [drag] and [letGo]. */
    fun start(): Boolean {
        finish()
        val top = page ?: return false
        val under = before() ?: return false
        addView(under, 0)
        layer(top, under)
        dragging = true
        move(0f)
        return true
    }

    fun drag(distance: Float) { if (dragging) move(distance.coerceIn(0f, width.toFloat())) }

    fun letGo(goBack: Boolean, velocity: Float) {
        dragging = false
        val top = above ?: return
        val under = below ?: return
        if (goBack) {
            page = under
            wentBack()
            settle(width.toFloat(), velocity) { removeView(top) }
        } else settle(0f, velocity) { removeView(under) }
    }

    private fun layer(top: View, under: View) {
        above = top
        below = under
        top.setLayerType(LAYER_TYPE_HARDWARE, null)
        under.setLayerType(LAYER_TYPE_HARDWARE, null)
        Smooth.view(top)
        Smooth.view(under)
    }

    private fun move(to: Float) {
        x = to
        above?.translationX = to
        below?.translationX = (to - width) * UNDER_SHARE
        invalidate()
    }

    private fun settle(to: Float, velocity: Float, end: () -> Unit) {
        atEnd = end
        if (width == 0 || !ValueAnimator.areAnimatorsEnabled()) return finish()
        spring = SpringAnimation(FloatValueHolder(x)).apply {
            setSpring(SpringForce(to).setStiffness(STIFFNESS).setDampingRatio(SpringForce.DAMPING_RATIO_NO_BOUNCY))
            setStartVelocity(velocity)
            minimumVisibleChange = 1f
            addUpdateListener { _, value, _ -> move(value.coerceIn(0f, width.toFloat())) }
            addEndListener { _, _, _, _ -> spring = null; finish() }
            start()
        }
    }

    /** Jumps to where the pages were going. */
    private fun finish() {
        spring?.let { spring = null; it.cancel() }
        // A drag that something else interrupted leaves the page where it was.
        if (dragging) { dragging = false; below?.let(::removeView) }
        atEnd().also { atEnd = {} }
        for (v in listOfNotNull(above, below)) { v.translationX = 0f; v.setLayerType(LAYER_TYPE_NONE, null) }
        above = null
        below = null
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val covered = if (width == 0) 1f else 1 - x / width
        if (child === above && x > 0) {
            canvas.save()
            canvas.translate(x - edgeWidth, 0f)
            canvas.drawRect(0f, 0f, edgeWidth, height.toFloat(), edge)
            canvas.restore()
        }
        val more = super.drawChild(canvas, child, drawingTime)
        if (child === below) {
            shade.color = (covered * SHADE).toInt() shl 24
            canvas.drawRect(0f, 0f, x, height.toFloat(), shade)
        }
        return more
    }

    // --- Dragging from anywhere on the page. Swipes from the very edge belong to Android, which passes them on. ---

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // A tap on a page that is still sliding means the page underneath is wanted now.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && spring != null) finish()
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                speed?.recycle()
                speed = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                speed?.addMovement(ev)
                val dx = ev.x - downX
                if (!dragging && ev.pointerCount == 1 && dx > slop && dx > 2 * abs(ev.y - downY) && start()) {
                    downX = ev.x
                    return true
                }
            }
        }
        return dragging
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        speed?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                if (!dragging) { if (dx > slop && dx > 2 * abs(ev.y - downY) && start()) downX = ev.x } else drag(dx)
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                val v = speed?.apply { computeCurrentVelocity(1000) }?.xVelocity ?: 0f
                letGo(goes(x, v), v)
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) letGo(false, 0f)
        }
        return true
    }

    /** A flick decides by itself. Otherwise it's whichever side is nearer. */
    private fun goes(at: Float, velocity: Float): Boolean {
        val flick = FLICK_DP * resources.displayMetrics.density
        return if (abs(velocity) > flick) velocity > 0 else at > width * 0.4f
    }

    companion object {
        private const val UNDER_SHARE = 0.28f
        private const val SHADE = 0x38
        private const val STIFFNESS = 420f
        private const val FLICK_DP = 350f
    }
}
