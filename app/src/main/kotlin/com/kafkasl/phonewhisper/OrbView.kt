package com.kafkasl.phonewhisper

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * A glowing gradient mic that swells and swirls with the voice it hears. In the thinking state it breathes
 * by itself. Everything is drawn from shaders made once, so a frame allocates nothing.
 */
class OrbView(context: Context) : View(context) {
    /** Loudness from 0 to 1. Safe to set from any thread. */
    @Volatile var level = 0f
    /** True while a voice is being heard, which sends rings out from the mic. */
    @Volatile var hearing = false
    /** True while the words are being finished and nobody is talking. */
    var thinking = false

    private class Glow(val color: Int, val speed: Double, val start: Double)

    private val glows = listOf(
        Glow(0xFF7C5CFF.toInt(), 0.9, 0.0),
        Glow(0xFFFF6FA5.toInt(), -0.7, 2.1),
        Glow(0xFF35C3FF.toInt(), 1.15, 4.2)
    )
    private val glowPaints = glows.map { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
    private val mic = context.getDrawable(R.drawable.ic_mic)!!.mutate()
    private var core = 0f
    private var smooth = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // The core takes just over half the width, which leaves room for the glow to grow.
        core = min(w, h) * 0.27f
        glows.forEachIndexed { i, g ->
            glowPaints[i].shader = RadialGradient(0f, 0f, core, intArrayOf(g.color, (g.color and 0x00FFFFFF) or 0x66000000, g.color and 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        }
        corePaint.shader = LinearGradient(-core, -core, core, core,
            intArrayOf(0xFF6A5BFF.toInt(), 0xFFB45CFF.toInt(), 0xFFFF6F91.toInt()), null, Shader.TileMode.CLAMP)
        shinePaint.shader = RadialGradient(-core * 0.35f, -core * 0.45f, core * 1.1f, 0x59FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        val half = (core * 0.52f).toInt()
        mic.setBounds(-half, -half, half, half)
    }

    override fun onDraw(canvas: Canvas) {
        val moving = ValueAnimator.areAnimatorsEnabled()
        val t = if (moving) SystemClock.uptimeMillis() / 1000.0 else 0.0
        val target = if (thinking) (0.22 + 0.14 * sin(t * 4)).toFloat() else level
        smooth += (target - smooth) * if (target > smooth) 0.35f else 0.1f

        canvas.translate(width / 2f, height / 2f)
        for (i in glows.indices) {
            val g = glows[i]
            val angle = g.start + t * g.speed * if (thinking) 2.4 else 1.0
            val reach = core * (0.14f + 0.24f * smooth)
            val size = 1.1f + 0.27f * smooth + (0.05 * sin(t * 2 + g.start)).toFloat()
            canvas.save()
            canvas.translate((cos(angle) * reach).toFloat(), (sin(angle) * reach).toFloat())
            canvas.scale(size, size)
            canvas.drawCircle(0f, 0f, core, glowPaints[i])
            canvas.restore()
        }
        if (!thinking && moving) {
            // One slow ring says it's listening. Two quick, bright ones say it hears a voice.
            for (i in 0 until if (hearing) 2 else 1) {
                val part = ((t * (if (hearing) 1.1 else 0.55) + i * 0.5) % 1.0).toFloat()
                ringPaint.alpha = ((1 - part) * if (hearing) 170 else 90).toInt()
                ringPaint.strokeWidth = core * 0.07f * (1 - 0.6f * part)
                canvas.drawCircle(0f, 0f, core * (0.95f + 0.75f * part), ringPaint)
            }
        }
        val swell = 1f + 0.07f * smooth
        canvas.save()
        canvas.scale(swell, swell)
        canvas.rotate(((t * 40) % 360).toFloat())
        canvas.drawCircle(0f, 0f, core * 0.92f, corePaint)
        canvas.restore()
        canvas.drawCircle(0f, 0f, core * 0.92f * swell, shinePaint)
        canvas.save()
        val lift = 1f + 0.12f * smooth
        canvas.scale(lift, lift)
        mic.draw(canvas)
        canvas.restore()
        if (isShown) postInvalidateOnAnimation()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate() else { level = 0f; smooth = 0f }
    }

    companion object {
        /** How much bigger the view is than the round mic inside it. */
        const val VIEW_TO_CORE = 1 / (0.27f * 2 * 0.92f)
    }
}
