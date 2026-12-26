package com.kafkasl.phonewhisper

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * Moves the live mic between the bubble and the top corner. The mic glides inside one see-through layer
 * that never takes touches, which stays smooth. Two small windows in the corner take the taps instead.
 */
class OrbStage(
    private val context: Context,
    private val wm: WindowManager,
    private val onFinish: () -> Unit,
    private val onCancel: () -> Unit
) {
    private val dp = context.resources.displayMetrics.density
    private val size = (ORB_DP * dp).toInt()
    private val orb = OrbView(context)
    private val stage = FrameLayout(context).apply {
        clipChildren = false
        addView(orb, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START))
        visibility = View.GONE
    }
    private val finishArea = View(context).apply {
        contentDescription = "Finish dictation"
        visibility = View.GONE
        setOnClickListener { onFinish() }
    }
    private val cancelButton = TextView(context).apply {
        text = "✕"
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(0xFFE8EAED.toInt())
        contentDescription = "Cancel dictation"
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xE61C1C1E.toInt())
        }
        visibility = View.GONE
        setOnClickListener { onCancel() }
    }
    /** True from the start of the glide out until the glide back is over. */
    var isOut = false
        private set
    /** True while the mic is out and not already on its way home. */
    val isStaying get() = isOut && !returning
    private var returning = false

    var level: Float
        get() = orb.level
        set(value) { orb.level = value }

    init {
        val untouchable = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        wm.addView(stage, params(WindowManager.LayoutParams.MATCH_PARENT, untouchable or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN))
        wm.addView(finishArea, params(size, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE))
        wm.addView(cancelButton, params((CANCEL_DP * dp).toInt(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE))
    }

    private fun params(size: Int, flags: Int) = WindowManager.LayoutParams(
        size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    /** Glides from the bubble, whose centre is at ([x], [y]) on screen, to the corner on the [left] or right. */
    fun goOut(x: Int, y: Int, bubblePx: Int, left: Boolean, top: Int, screenWidth: Int) {
        val fresh = !isOut
        isOut = true
        returning = false
        val cornerX = if (left) 0 else screenWidth - size
        val small = bubblePx * OrbView.VIEW_TO_CORE / size
        orb.animate().cancel()
        orb.thinking = false
        stage.visibility = View.VISIBLE
        place(finishArea, cornerX, top)
        val cancelSize = (CANCEL_DP * dp).toInt()
        place(cancelButton, if (left) size else screenWidth - size - cancelSize, top + (size - cancelSize) / 2)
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
            val endX = (cornerX - at[0]).toFloat()
            val endY = (top - at[1]).toFloat()
            glide(endX, endY, 1f) {}
        }
        finishArea.visibility = View.VISIBLE
        cancelButton.alpha = 0f
        cancelButton.visibility = View.VISIBLE
        cancelButton.animate().alpha(1f).setStartDelay(GLIDE_MS / 2).setDuration(180).start()
    }

    /** The voice part is over. The mic stays in the corner and breathes until the words are ready. */
    fun think() {
        orb.thinking = true
        finishArea.visibility = View.GONE
    }

    /** Glides back into the bubble, whose centre is at ([x], [y]) on screen, then calls [landed]. */
    fun goBack(x: Int, y: Int, bubblePx: Int, landed: () -> Unit) {
        if (!isStaying) return
        returning = true
        finishArea.visibility = View.GONE
        cancelButton.animate().cancel()
        cancelButton.visibility = View.GONE
        orb.level = 0f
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
        for (v in listOf(stage, finishArea, cancelButton)) try { wm.removeView(v) } catch (_: Exception) {}
    }

    companion object {
        const val ORB_DP = 92
        private const val CANCEL_DP = 34
        const val GLIDE_MS = 420L
        /** Leaves quickly and settles gently. */
        private val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
