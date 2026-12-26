package com.kafkasl.phonewhisper

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.PathParser
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * The one place that says how the app looks: colors, corners, type and motion. The app's screens, the bubble,
 * the live mic and the keyboard all read it. res/values/colors.xml repeats the colors that Android's own
 * dialogs need, so change both together.
 */
object Look {
    const val BACKGROUND = 0xFF0B0A12.toInt()
    const val CARD = 0xFF171522.toInt()
    const val LINE = 0xFF2A2740.toInt()
    const val INK = 0xFFF5F3FF.toInt()
    const val MUTED = 0xFFAAA5C2.toInt()
    const val ACCENT = 0xFFB79BFF.toInt()
    const val TINT = 0xFF282142.toInt()
    const val ON_FILL = 0xFFFFFFFF.toInt()
    const val WARNING = 0xFFFFB45C.toInt()
    const val DANGER = 0xFFFF6B81.toInt()

    /** The mic's own colors, in order. */
    const val VIOLET = 0xFF8B5CFF.toInt()
    const val PINK = 0xFFFF5FA8.toInt()
    const val BLUE = 0xFF4AA8FF.toInt()
    /** Buttons and switches: deep enough for white text on top. */
    val FILL get() = intArrayOf(0xFF7A48F5.toInt(), 0xFFD8408C.toInt())
    /** Live waves, from left to right. */
    val WAVES get() = intArrayOf(BLUE, VIOLET, PINK)

    /** Keyboard. */
    const val KEYBOARD = 0xFF110F1B.toInt()
    const val KEY = 0xFF262338.toInt()
    const val KEY_SIDE = 0xFF1B1929.toInt()

    /** Corner sizes, in dp. */
    const val CARD_CORNER = 22f
    const val BUTTON_CORNER = 26f
    const val KEY_CORNER = 10f

    /** Motion: quick to start, soft to land. */
    const val QUICK_MS = 180L
    const val GLIDE_MS = 420L
    val EASE: Interpolator get() = PathInterpolator(0.2f, 0.9f, 0.2f, 1f)

    fun regular(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.sora_regular) ?: Typeface.DEFAULT
    fun strong(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.sora_semibold) ?: Typeface.DEFAULT_BOLD

    fun box(ctx: Context, color: Int, corner: Float, stroke: Int = 0) = GradientDrawable().apply {
        val dp = ctx.resources.displayMetrics.density
        cornerRadius = corner * dp
        setColor(color)
        if (stroke != 0) setStroke(dp.toInt().coerceAtLeast(1), stroke)
    }

    fun card(ctx: Context) = box(ctx, CARD, CARD_CORNER, LINE)

    fun fill(ctx: Context, corner: Float = BUTTON_CORNER) = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, FILL).apply {
        cornerRadius = corner * ctx.resources.displayMetrics.density
    }

    /** The resting mic: the live one's colors, standing still so it costs no battery. */
    fun orb() = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(BLUE, VIOLET, PINK)).apply {
        shape = GradientDrawable.OVAL
    }

    /** Turns a column into a card with thin lines between its rows. */
    fun asCard(column: LinearLayout) {
        column.background = card(column.context)
        column.clipToOutline = true
        lines(column)
    }

    fun lines(column: LinearLayout) {
        val dp = column.resources.displayMetrics.density
        val side = (16 * dp).toInt()
        val line = GradientDrawable().apply { setColor(LINE); setSize(0, dp.toInt().coerceAtLeast(1)) }
        column.dividerDrawable = InsetDrawable(line, side, 0, side, 0)
        column.showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    }

    fun press(button: View) {
        button.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(QUICK_MS).setInterpolator(EASE).start()
            }
            false
        }
    }

    /** The main button of a screen. */
    fun primary(button: MaterialButton) {
        val ctx = button.context
        button.backgroundTintList = null
        button.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), fill(ctx), fill(ctx))
        button.setTextColor(ON_FILL)
        button.typeface = strong(ctx)
        press(button)
    }

    fun switch(ctx: Context) = MaterialSwitch(ctx).apply {
        val dp = resources.displayMetrics.density
        fun track(on: Boolean) = (if (on) fill(ctx, 14f) else box(ctx, LINE, 14f)).apply { setSize((46 * dp).toInt(), (28 * dp).toInt()) }
        trackTintList = null
        trackDecorationDrawable = null
        trackDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), track(true))
            addState(intArrayOf(), track(false))
        }
        thumbTintList = null
        thumbIconDrawable = null
        // A layer keeps the gap around the thumb. An inset would report it as empty and the thumb would drift.
        thumbDrawable = LayerDrawable(arrayOf(GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ON_FILL)
            setSize((22 * dp).toInt(), (22 * dp).toInt())
        })).apply { (3 * dp).toInt().let { setLayerInset(0, it, it, it, it) } }
        showText = false
        minWidth = 0
    }

    /** An icon in a soft tile, for the start of a row. */
    fun tile(ctx: Context, icon: Icon) = View(ctx).apply {
        background = box(ctx, TINT, CARD_CORNER / 2)
        foreground = IconDrawable(icon, ACCENT)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Line icons drawn on a 24 by 24 grid. */
    enum class Icon(val path: String) {
        MIC("M12,3a3,3 0 0 1 3,3v5a3,3 0 0 1 -6,0v-5a3,3 0 0 1 3,-3zM5.5,11.500a6.500,6.500 0 0 0 13,0M12,18v3"),
        KEY("M4,15a4,4 0 1 0 8,0a4,4 0 1 0 -8,0M11,12l8,-8M16,7l3,3"),
        DONE("M5,12.500l4.500,4.500l9.500,-10"),
        CHAT("M4,5h16v11h-10l-4,4v-4h-2z"),
        BOOK("M5,4h11a3,3 0 0 1 3,3v13h-11a3,3 0 0 1 -3,-3zM9,9h6"),
        PEN("M4,20l1,-5l11,-11l4,4l-11,11z"),
        UPDATE("M12,4v11M7,10l5,5l5,-5M5,20h14"),
        HELP("M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0M9.500,9.500a2.500,2.500 0 1 1 3.600,2.200c-0.800,0.400 -1.100,0.900 -1.100,1.800M12,17v0.010"),
        BUBBLE("M9,12a3,3 0 1 0 6,0a3,3 0 1 0 -6,0M4,12a8,8 0 1 0 16,0a8,8 0 1 0 -16,0"),
        SOUND("M4,10v4h4l5,4v-12l-5,4zM17,9a4,4 0 0 1 0,6"),
        KEYBOARD("M5,6h14a2,2 0 0 1 2,2v8a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-8a2,2 0 0 1 2,-2M7,10h0.010M11,10h0.010M15,10h0.010M8,14h8"),
        TEXT("M5,6h14M5,12h14M5,18h8"),
        PHONE("M8,3h8a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-8a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2M11,18h2"),
        CLOCK("M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0M12,7v5l3,2"),
        BLOCK("M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0M5.700,5.700l12.600,12.600"),
        GUIDE("M9,6h11M9,12h11M9,18h11M4,6h0.010M4,12h0.010M4,18h0.010"),
        PLAY("M8,5l11,7l-11,7z"),
        BATTERY("M5,8h12a2,2 0 0 1 2,2v4a2,2 0 0 1 -2,2h-12a2,2 0 0 1 -2,-2v-4a2,2 0 0 1 2,-2M21.500,11v2M7,12h4"),
        MORE("M4,7h9M18,7h2M4,17h2M11,17h9M13,7a2.500,2.500 0 1 0 5,0a2.500,2.500 0 1 0 -5,0M6,17a2.500,2.500 0 1 0 5,0a2.500,2.500 0 1 0 -5,0"),
    }

    class IconDrawable(icon: Icon, color: Int) : Drawable() {
        private val source: Path = PathParser.createPathFromPathData(icon.path)
        private val shape = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            // The icon takes a bit more than half its tile.
            val scale = bounds.width() * 0.56f / 24
            source.transform(Matrix().apply {
                setScale(scale, scale)
                postTranslate(bounds.exactCenterX() - 12 * scale, bounds.exactCenterY() - 12 * scale)
            }, shape)
            paint.strokeWidth = 1.9f * scale
        }

        override fun draw(canvas: Canvas) = canvas.drawPath(shape, paint)
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
