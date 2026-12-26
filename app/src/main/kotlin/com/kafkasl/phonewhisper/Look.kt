package com.kafkasl.phonewhisper

import android.app.UiModeManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatDelegate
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
    /** Whether the app is dark right now. Every color below follows it, so read colors when drawing, not before. */
    @Volatile var dark = false
        private set

    enum class Mode(val label: String) { AUTO("Same as your phone"), LIGHT("Light"), DARK("Dark") }
    private const val KEY_MODE = "look_mode"

    fun mode(ctx: Context) = ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_MODE, null)
        .let { saved -> Mode.entries.firstOrNull { it.name == saved } } ?: Mode.AUTO

    /** True for dark and false for light, or null when the app follows the phone. */
    fun picked(ctx: Context): Boolean? = when (mode(ctx)) {
        Mode.AUTO -> null
        Mode.LIGHT -> false
        Mode.DARK -> true
    }

    fun setMode(ctx: Context, mode: Mode) {
        ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_MODE, mode.name).apply()
        apply(ctx)
    }

    /** Tells Android the choice, so its splash screen and the keyboard follow too. */
    fun apply(ctx: Context) {
        val mode = mode(ctx)
        if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(when (mode) {
                Mode.AUTO -> UiModeManager.MODE_NIGHT_AUTO
                Mode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                Mode.DARK -> UiModeManager.MODE_NIGHT_YES
            })
        } else {
            AppCompatDelegate.setDefaultNightMode(when (mode) {
                Mode.AUTO -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                Mode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                Mode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            })
        }
    }

    /** Reads the current choice and the phone's setting. True when it changed, so what is on screen needs new colors. */
    fun follow(ctx: Context): Boolean {
        val now = picked(ctx) ?: (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
        return (now != dark).also { dark = now }
    }

    // The keyboard's settings need both sets at once.
    const val NIGHT_LINE = 0xFF4B4D50
    const val NIGHT_TINT = 0xFF45526B
    const val NIGHT_DANGER = 0xFFFF8A9B
    const val NIGHT_OFF = 0xFF6B6E73

    private fun pick(light: Long, night: Long) = (if (dark) night else light).toInt()

    val BACKGROUND get() = pick(0xFFF4F5F8, 0xFF1E1F21)
    val CARD get() = pick(0xFFFFFFFF, 0xFF38393B)
    val LINE get() = pick(0xFFE1E4EC, NIGHT_LINE)
    val INK get() = pick(0xFF12131A, 0xFFE8EAED)
    val MUTED get() = pick(0xFF606675, 0xFFBDC1C6)
    val ACCENT get() = pick(0xFF1459E0, 0xFFA8C8FB)
    val TINT get() = pick(0xFFE2EBFF, NIGHT_TINT)
    const val ON_FILL = 0xFFFFFFFF.toInt()
    val WARNING get() = pick(0xFFA85400, 0xFFFFB870)
    val WARNING_TINT get() = pick(0xFFFFEBD3, 0xFF5A4630)
    val DANGER get() = pick(0xFFD42C48, NIGHT_DANGER)
    /** A switch that is off: clear to see on its card. */
    val OFF get() = pick(0xFFC3C9D6, NIGHT_OFF)

    /** The ring around the mic. It ends where it starts, so it has no seam. */
    val RING get() = intArrayOf(0xFF1769FF.toInt(), 0xFF19C3D0.toInt(), 0xFF7D5CFF.toInt(), 0xFF1769FF.toInt())
    /** The same ring while the words are being finished, clearly another color. */
    val RING_FINISHING get() = intArrayOf(0xFFFF5FA2.toInt(), 0xFFFFA24C.toInt(), 0xFFC04DFF.toInt(), 0xFFFF5FA2.toInt())
    /** Buttons and switches: deep enough for white text on top. */
    val FILL get() = intArrayOf(0xFF1459E0.toInt(), 0xFF0B8794.toInt())
    /** Live bars, from left to right. */
    val WAVES get() = intArrayOf(0xFF7D5CFF.toInt(), 0xFF1769FF.toInt(), 0xFF12AEBB.toInt())

    /** The same bars, bright enough for the black pill around the camera. */
    val WAVES_ON_BLACK get() = intArrayOf(0xFFA48DFF.toInt(), 0xFF4C97FF.toInt(), 0xFF35DBE6.toInt())

    /** Keyboard. */
    const val KEYBOARD = 0xFFE6E9F0.toInt()
    const val KEY = 0xFFFFFFFF.toInt()
    const val KEY_SIDE = 0xFFD3D8E4.toInt()
    const val KEY_ENTER = 0xFFA8C8FB.toInt()
    const val ON_KEY_ENTER = 0xFF062D6E.toInt()

    /** The keyboard while the phone is in dark mode. */
    const val NIGHT_KEYBOARD = 0xFF1E1F21.toInt()
    const val NIGHT_KEY = 0xFF38393B.toInt()
    const val NIGHT_KEY_SIDE = 0xFF454746.toInt()
    const val NIGHT_INK = 0xFFE8EAED.toInt()
    const val NIGHT_MUTED = 0xFFBDC1C6.toInt()

    /** Corner sizes, in dp. */
    const val CARD_CORNER = 26f
    const val BUTTON_CORNER = 26f
    const val KEY_CORNER = 7f

    /** Motion: quick to start, soft to land. */
    const val QUICK_MS = 180L
    const val GLIDE_MS = 420L
    val EASE: Interpolator get() = PathInterpolator(0.2f, 0f, 0f, 1f)

    fun regular(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.look_regular) ?: Typeface.DEFAULT
    fun strong(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.look_strong) ?: Typeface.DEFAULT_BOLD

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

    /** The resting mic's disc and ring, standing still so it costs no battery. */
    fun mic(ring: IntArray = RING, disc: Int? = null) = MicDrawable(ring, disc)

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
        fun track(on: Boolean) = (if (on) fill(ctx, 14f) else box(ctx, OFF, 14f)).apply { setSize((46 * dp).toInt(), (28 * dp).toInt()) }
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
    fun tile(ctx: Context, icon: Icon, color: Int = ACCENT, back: Int = TINT) = View(ctx).apply {
        background = box(ctx, back, 14f)
        foreground = IconDrawable(icon, color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Line icons drawn on a 24 by 24 grid. */
    enum class Icon(val path: String) {
        MIC("M12,3a3,3 0 0 1 3,3v5a3,3 0 0 1 -6,0v-5a3,3 0 0 1 3,-3zM5.5,11.500a6.500,6.500 0 0 0 13,0M12,18v3"),
        KEY("M4,15a4,4 0 1 0 8,0a4,4 0 1 0 -8,0M11,12l8,-8M16,7l3,3"),
        DONE("M5,12.500l4.500,4.500l9.500,-10"),
        BACK("M15,5l-7,7l7,7"),
        CLOSE("M6.500,6.500l11,11M17.500,6.500l-11,11"),
        CHAT("M4,5h16v11h-10l-4,4v-4h-2z"),
        BOOK("M5,4h11a3,3 0 0 1 3,3v13h-11a3,3 0 0 1 -3,-3zM9,9h6"),
        PEN("M4,20l1,-5l11,-11l4,4l-11,11z"),
        UPDATE("M12,4v11M7,10l5,5l5,-5M5,20h14"),
        INFO("M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0M12,11v6M12,7.500v0.010"),
        CODE("M9,7l-5,5l5,5M15,7l5,5l-5,5"),
        BUG("M8,10a4,4 0 0 1 8,0v5a4,4 0 0 1 -8,0zM8,12h-4M20,12h-4M8,16l-3,3M16,16l3,3M8,9l-3,-3M16,9l3,-3"),
        HELP("M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0M9.500,9.500a2.500,2.500 0 1 1 3.600,2.200c-0.800,0.400 -1.100,0.900 -1.100,1.800M12,17v0.010"),
        BUBBLE("M9,12a3,3 0 1 0 6,0a3,3 0 1 0 -6,0M4,12a8,8 0 1 0 16,0a8,8 0 1 0 -16,0"),
        SOUND("M4,10v4h4l5,4v-12l-5,4zM17,9a4,4 0 0 1 0,6"),
        KEYBOARD("M5,6h14a2,2 0 0 1 2,2v8a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-8a2,2 0 0 1 2,-2M7,10h0.010M11,10h0.010M15,10h0.010M8,14h8"),
        LEARN("M12,3l2.200,5.800l5.800,2.200l-5.800,2.200l-2.200,5.800l-2.200,-5.800l-5.800,-2.200l5.800,-2.200zM19,17v4M17,19h4"),
        TEXT("M5,6h14M5,12h14M5,18h8"),
        PHONE("M8,3h8a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-8a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2M11,18h2"),
        CLOCK("M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0M12,7v5l3,2"),
        BLOCK("M3,12a9,9 0 1 0 18,0a9,9 0 1 0 -18,0M5.700,5.700l12.600,12.600"),
        GUIDE("M9,6h11M9,12h11M9,18h11M4,6h0.010M4,12h0.010M4,18h0.010"),
        PLAY("M8,5l11,7l-11,7z"),
        BATTERY("M5,8h12a2,2 0 0 1 2,2v4a2,2 0 0 1 -2,2h-12a2,2 0 0 1 -2,-2v-4a2,2 0 0 1 2,-2M21.500,11v2M7,12h4"),
        MOON("M20,14.500a8.500,8.500 0 1 1 -10.500,-10.500a7,7 0 0 0 10.500,10.500z"),
        ALERT("M12,4l9,16h-18zM12,10v4M12,17v0.010"),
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

    /** A disc with a gradient ring and a soft shadow. Without a [fill] it is white in light mode and gray in dark mode. */
    class MicDrawable(private val ring: IntArray, private val fill: Int? = null) : Drawable() {
        private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = ring[0] }
        private var radius = 0f
        /** Leaves out the disc, to lay one ring over another. */
        var ringOnly = false
        /** How far the ring's colors have turned, in degrees. */
        var turn = 0f

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            radius = bounds.width() / 2f * DISC
            // Half of the ring's line falls inside the disc's edge, so the two meet.
            edge.strokeWidth = radius * 0.17f
            edge.shader = if (ring.size > 1) SweepGradient(0f, 0f, ring, null) else null
            if (ring.size == 1) edge.color = ring[0]
            seam.strokeWidth = edge.strokeWidth
            disc.setShadowLayer(radius * 0.13f, 0f, radius * 0.05f, 0x4D1A2A55)
        }

        override fun draw(canvas: Canvas) {
            // Read each time, because light and dark can change while this is on screen.
            val alpha = disc.alpha
            disc.color = fill ?: CARD
            disc.alpha = alpha
            canvas.save()
            canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
            if (!ringOnly) canvas.drawCircle(0f, 0f, radius, disc)
            canvas.rotate(turn)
            val line = radius - edge.strokeWidth / 2
            canvas.drawCircle(0f, 0f, line, edge)
            // The gradient can leave a thin stray line where its end meets its start.
            if (ring.size > 1) canvas.drawArc(-line, -line, line, line, -2f, 4f, false, seam)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) { disc.alpha = alpha; edge.alpha = alpha; seam.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { edge.colorFilter = filter; seam.colorFilter = filter }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

        companion object {
            /** The disc's share of the space. The rest holds its shadow. */
            const val DISC = 0.86f
        }
    }
}
