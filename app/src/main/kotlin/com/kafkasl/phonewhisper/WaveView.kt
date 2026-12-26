package com.kafkasl.phonewhisper

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Rounded bars that rise and fall with the sound the microphone hears, and rest as dots in silence. */
class WaveView(context: Context, private val bars: Int, barColor: Int, private val gradient: IntArray? = null) : View(context) {
    /** Loudness from 0 to 1. Safe to set from any thread. */
    @Volatile var level = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = barColor }
    private var smooth = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        gradient?.let { paint.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, it, null, Shader.TileMode.CLAMP) }
    }

    override fun onDraw(canvas: Canvas) {
        // Rises quickly and settles slowly, which reads as natural speech.
        smooth += (level - smooth) * if (level > smooth) 0.45f else 0.12f
        val slot = width.toFloat() / bars
        val bar = slot * 0.5f
        val seconds = SystemClock.uptimeMillis() / 1000.0
        for (i in 0 until bars) {
            val ripple = 0.55 + 0.45 * sin(seconds * 9 + i * 1.7) * sin(seconds * 3.1 + i * 0.6)
            val middle = 1 - 0.5 * abs(2.0 * (i + 0.5) / bars - 1)
            val h = (bar + (height - bar) * smooth * ripple * middle).toFloat().coerceIn(bar, height.toFloat())
            val x = i * slot + (slot - bar) / 2
            canvas.drawRoundRect(x, (height - h) / 2, x + bar, (height + h) / 2, bar / 2, bar / 2, paint)
        }
        if (isShown) postInvalidateOnAnimation()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate() else { level = 0f; smooth = 0f }
    }

    companion object {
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
