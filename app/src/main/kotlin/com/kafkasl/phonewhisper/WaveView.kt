package com.kafkasl.phonewhisper

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * An equalizer: each bar is one part of the sound the microphone hears right now, low notes on the left.
 * The bars lie flat in silence and have no motion of their own.
 */
class WaveView(context: Context, private val bars: Int, private val gradient: IntArray = Look.WAVES) : View(context) {
    /** Where the sound is measured. Null lets the bars sink back to flat. */
    @Volatile var meter: SoundMeter? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shown = FloatArray(bars)
    private var drawnAt = 0L
    val frames = FrameCount()

    init { Smooth.view(this) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        paint.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, gradient, null, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val levels = meter?.levels
        // By time, not by frame, so the motion is the same on a screen of any speed and only gets finer.
        val time = AnimationUtils.currentAnimationTimeMillis()
        val passed = if (drawnAt == 0L) 16f else (time - drawnAt).coerceIn(1, 100).toFloat()
        drawnAt = time
        val rise = 1 - exp(-passed / RISE_MS)
        val fall = 1 - exp(-passed / FALL_MS)
        if (levels != null) frames.frame(System.nanoTime())
        val slot = width.toFloat() / bars
        val bar = slot * 0.55f
        for (i in 0 until bars) {
            val now = if (levels == null) 0f else at(levels, i.toFloat() / (bars - 1).coerceAtLeast(1))
            // Up fast, and down a little slower so the eye can follow.
            shown[i] += (now - shown[i]) * if (now > shown[i]) rise else fall
            val h = bar + (height - bar) * shown[i]
            val x = i * slot + (slot - bar) / 2
            canvas.drawRoundRect(x, (height - h) / 2, x + bar, (height + h) / 2, bar / 2, bar / 2, paint)
        }
        if (isShown) postInvalidateOnAnimation()
    }

    /** The level [part] of the way through [levels], between the two nearest bands. */
    private fun at(levels: FloatArray, part: Float): Float {
        val x = part * (levels.size - 1)
        val i = x.toInt().coerceAtMost(levels.size - 2)
        return levels[i] + (levels[i + 1] - levels[i]) * (x - i)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        drawnAt = 0L
        if (isVisible) invalidate() else shown.fill(0f)
    }

    companion object {
        private const val RISE_MS = 26f
        private const val FALL_MS = 70f

        /** Loudness of 16-bit little-endian audio, scaled so quiet speech already shows clearly. */
        fun levelOf(pcm: ByteArray, from: Int, length: Int): Float {
            val samples = length / 2
            if (samples == 0) return 0f
            var sum = 0.0
            for (i in 0 until samples) {
                val at = from + i * 2
                val v = ((pcm[at + 1].toInt() shl 8) or (pcm[at].toInt() and 0xFF)) / 32768.0
                sum += v * v
            }
            val db = 20 * log10(sqrt(sum / samples).coerceAtLeast(1e-6))
            return ((db + 52) / 38).coerceIn(0.0, 1.0).toFloat()
        }
    }
}
