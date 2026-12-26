package com.kafkasl.phonewhisper

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import kotlin.math.min

/**
 * The mic: a white disc with a gradient ring. It never pulses, because the live bars beside it are what
 * show the sound. The ring's colors turn only while the words are being finished.
 */
class OrbView(context: Context) : View(context) {
    /** True while the words are being finished and nobody is talking. */
    var thinking = false
        set(value) { field = value; since = SystemClock.uptimeMillis(); invalidate() }

    private val disc = Look.mic()
    private val mic = context.getDrawable(R.drawable.ic_mic)!!.mutate().apply { setTint(Look.INK) }
    private var since = 0L

    init { Smooth.view(this) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val half = (min(w, h) * CORE / 2 / Look.MicDrawable.DISC).toInt()
        disc.setBounds(-half, -half, half, half)
        val glyph = (min(w, h) * CORE * 0.27f).toInt()
        mic.setBounds(-glyph, -glyph, glyph, glyph)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, height / 2f)
        val turning = thinking && ValueAnimator.areAnimatorsEnabled()
        disc.turn = if (turning) (SystemClock.uptimeMillis() - since) * 0.36f % 360 else 0f
        disc.draw(canvas)
        mic.draw(canvas)
        if (turning && isShown) postInvalidateOnAnimation()
    }

    companion object {
        /** The disc's share of the view. The rest leaves room for its shadow. */
        private const val CORE = 0.6f
        /** How much bigger the view is than the round mic inside it. */
        const val VIEW_TO_CORE = 1 / CORE
    }
}
