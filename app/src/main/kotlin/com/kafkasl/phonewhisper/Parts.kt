package com.kafkasl.phonewhisper

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton

/** The pieces every screen and sheet is built from, so they all look and move the same. */
class Parts(private val ctx: Context) {
    private val density = ctx.resources.displayMetrics.density
    fun dp(n: Int) = (n * density).toInt()

    fun column(side: Int = 0, ends: Int = 0) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(side), dp(ends), dp(side), dp(ends))
    }

    fun text(words: CharSequence, size: Float = 14f, color: Int = Look.MUTED, strong: Boolean = false) = TextView(ctx).apply {
        text = words
        textSize = size
        typeface = if (strong) Look.strong(ctx) else Look.regular(ctx)
        setTextColor(color)
    }

    /** The small heading over a card. */
    fun label(words: String) = text(words, 13.5f, Look.ACCENT, strong = true).apply { setPadding(dp(12), dp(16), dp(12), dp(8)) }

    fun pressable(view: View, corner: Float, color: Int, onClick: () -> Unit) {
        val shape = Look.box(ctx, color, corner)
        view.background = RippleDrawable(ColorStateList.valueOf(ripple()), shape, shape)
        view.isFocusable = true
        view.setOnClickListener { onClick() }
        Look.press(view)
    }

    private fun ripple() = (Look.ACCENT and 0x00FFFFFF) or 0x22000000

    /** One line of a card. The subtitle can change later through its tag, or be left out. */
    fun row(icon: Look.Icon?, title: String, subtitle: String, end: View? = null, onClick: (() -> Unit)? = null) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(14), dp(9), dp(14), dp(9))
        if (onClick != null) {
            background = RippleDrawable(ColorStateList.valueOf(ripple()), null, GradientDrawable().apply { setColor(-1) })
            isFocusable = true
            setOnClickListener { onClick() }
        }
        icon?.let { addView(Look.tile(ctx, it), LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) }) }
        addView(column().apply {
            addView(text(title, 15f, Look.INK, strong = true))
            addView(text(subtitle, 13f).apply { tag = SUBTITLE; visibility = if (subtitle.isEmpty()) View.GONE else View.VISIBLE })
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        end?.let { addView(it, LinearLayout.LayoutParams(it.layoutParams?.width ?: WRAP, it.layoutParams?.height ?: WRAP).apply { marginStart = dp(10) }) }
    }

    fun switchRow(icon: Look.Icon?, title: String, subtitle: String, on: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val switch = Look.switch(ctx).apply { isChecked = on; isClickable = false; isFocusable = false }
        return row(icon, title, subtitle, switch) {
            switch.isChecked = !switch.isChecked
            onChange(switch.isChecked)
        }
    }

    /** A choice with a round mark that fills when it's picked. */
    fun choiceRow(title: String, picked: Boolean, onClick: () -> Unit) = row(null, title, "", mark(picked), onClick)

    private fun mark(on: Boolean) = View(ctx).apply {
        layoutParams = ViewGroup.LayoutParams(dp(24), dp(24))
        background = if (on) Look.fill(ctx, 12f) else Look.box(ctx, 0, 12f, Look.OFF)
        if (on) foreground = Look.IconDrawable(Look.Icon.DONE, Look.ON_FILL)
        contentDescription = if (on) "Selected" else ""
    }

    fun card(vararg rows: View) = column(0, 4).apply { rows.forEach(::addView); Look.asCard(this) }

    /** The friendly line a page ends with. */
    fun closing(words: String) = text(words, 13.5f).apply {
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(20), dp(24), dp(14))
    }

    fun note(words: String) = text(words, 14f, Look.INK).apply {
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = Look.box(ctx, Look.TINT, 20f)
    }

    fun field(value: String, hint: String, lines: Int = 1) = EditText(ctx).apply {
        setText(value)
        this.hint = hint
        textSize = 15.5f
        typeface = Look.regular(ctx)
        setTextColor(Look.INK)
        setHintTextColor(Look.MUTED)
        background = Look.box(ctx, Look.BACKGROUND, 20f, Look.LINE)
        setPadding(dp(16), dp(13), dp(16), dp(13))
        gravity = Gravity.TOP or Gravity.START
        inputType = if (lines > 1) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if (lines > 1) { minLines = lines; maxLines = lines + 5 }
    }

    enum class Kind { MAIN, SOFT }

    fun button(words: String, kind: Kind = Kind.MAIN, small: Boolean = false, onClick: () -> Unit) = MaterialButton(ctx).apply {
        text = words
        textSize = if (small) 13.5f else 15.5f
        insetTop = 0
        insetBottom = 0
        minimumHeight = dp(if (small) 38 else 52)
        minHeight = minimumHeight
        minimumWidth = 0
        minWidth = 0
        if (small) setPadding(dp(14), 0, dp(14), 0)
        stateListAnimator = null
        Look.primary(this)
        if (kind == Kind.SOFT) {
            background = RippleDrawable(ColorStateList.valueOf(ripple()), Look.box(ctx, Look.TINT, Look.BUTTON_CORNER), null)
            setTextColor(if (Look.dark) Look.INK else Look.ACCENT)
        }
        setOnClickListener { onClick() }
    }

    /** The name of a page, with a way back. */
    fun header(title: String, back: () -> Unit) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(View(ctx).apply {
            pressable(this, 22f, Look.CARD, back)
            foreground = Look.IconDrawable(Look.Icon.BACK, Look.INK)
            contentDescription = "Back"
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        addView(text(title, 23f, Look.INK, strong = true).apply { letterSpacing = -0.02f })
    }

    companion object {
        const val SUBTITLE = "subtitle"
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        fun LinearLayout.add(view: View, top: Int = 0) = addView(view, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = (top * resources.displayMetrics.density).toInt()
        })
    }
}

/** What the app shows instead of Android's own pop-ups: a card that slides up from the bottom. */
class Sheet(private val screen: Activity, title: String) {
    private val parts = Parts(screen)
    private val dialog = Dialog(screen, R.style.Look_Sheet)
    private val body = parts.column()
    private val buttons = LinearLayout(screen).apply { setPadding(0, parts.dp(16), 0, 0); visibility = View.GONE }
    private val card = Card(screen, ::close).apply { orientation = LinearLayout.VERTICAL; setPadding(parts.dp(20), parts.dp(12), parts.dp(20), parts.dp(12)) }

    /** Follows the finger down, and closes the sheet when it's let go far enough or with a flick. */
    private class Card(ctx: Context, val away: () -> Unit) : LinearLayout(ctx) {
        private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var pulling = false
        private var speed: android.view.VelocityTracker? = null

        private fun atTop(v: View): Boolean = if (v is ScrollView) v.scrollY == 0 else
            v !is ViewGroup || (0 until v.childCount).all { atTop(v.getChildAt(it)) }

        /** Goes by the screen, because the card itself moves under the finger. */
        private fun follow(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    pulling = false
                    speed?.recycle()
                    speed = android.view.VelocityTracker.obtain()
                    animate().cancel()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - downY
                    if (!pulling && dy > slop && dy > 2 * kotlin.math.abs(ev.rawX - downX) && atTop(this)) { pulling = true; downY = ev.rawY }
                    if (pulling) translationY = (ev.rawY - downY).coerceAtLeast(0f)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pulling) {
                    pulling = false
                    val fast = speed?.apply { computeCurrentVelocity(1000) }?.yVelocity ?: 0f
                    if (ev.actionMasked == MotionEvent.ACTION_UP && (fast > 900 * resources.displayMetrics.density || translationY > height * 0.3f)) away()
                    else animate().translationY(0f).setDuration(Look.GLIDE_MS).setInterpolator(Look.EASE).start()
                }
            }
            MotionEvent.obtain(ev).let { it.setLocation(ev.rawX, ev.rawY); speed?.addMovement(it); it.recycle() }
            return pulling
        }

        override fun onInterceptTouchEvent(ev: MotionEvent) = follow(ev)
        @Suppress("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean { if (ev.actionMasked != MotionEvent.ACTION_DOWN) follow(ev); return true }
    }

    init {
        with(Parts) {
            card.background = Look.box(screen, if (Look.dark) SHEET_NIGHT else Look.CARD, 30f)
            card.addView(View(screen).apply { background = Look.box(screen, Look.LINE, 2f) },
                LinearLayout.LayoutParams(parts.dp(36), parts.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = parts.dp(12) })
            card.add(parts.text(title, 20f, Look.INK, strong = true).apply { letterSpacing = -0.01f })
            card.addView(ScrollView(screen).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(body)
            }, LinearLayout.LayoutParams(Parts.MATCH, Parts.WRAP, 1f).apply { topMargin = parts.dp(8) })
            card.add(buttons)
        }
    }

    fun text(words: CharSequence) = apply { with(Parts) { body.add(parts.text(words, 15f).apply { setLineSpacing(parts.dp(2).toFloat(), 1f) }, 2) } }
    fun view(view: View, top: Int = 8) = apply { with(Parts) { body.add(view, top) } }
    fun onClose(block: () -> Unit) = apply { dialog.setOnDismissListener { block() } }

    /** Rows with one picked. With [stay] the sheet stays open and moves the mark, so choices can be tried out. */
    fun choices(names: List<String>, picked: Int, stay: Boolean = false, onPick: (Int) -> Unit) = apply {
        val rows = parts.column()
        fun fill(now: Int) {
            rows.removeAllViews()
            names.forEachIndexed { i, name ->
                rows.addView(parts.choiceRow(name, i == now) { onPick(i); if (stay) fill(i) else close() })
            }
        }
        fill(picked)
        Look.lines(rows)
        view(rows)
    }

    /** Buttons share one line, in the order they're added. */
    fun button(words: String, kind: Parts.Kind = Parts.Kind.MAIN, stay: Boolean = false, onClick: () -> Unit = {}) = apply {
        buttons.visibility = View.VISIBLE
        buttons.addView(parts.button(words, kind) { onClick(); if (!stay) close() }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, parts.dp(52), 1f).apply { if (buttons.childCount > 0) marginStart = parts.dp(10) })
    }

    fun show() = apply {
        val edge = parts.dp(10)
        dialog.setContentView(FrameLayout(screen).apply { setPadding(edge, edge * 3, edge, edge); addView(card) })
        dialog.setCanceledOnTouchOutside(true)
        dialog.window!!.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            val params = attributes
            if (Smooth.set(screen, params, true)) attributes = params
        }
        if (!screen.isFinishing) dialog.show()
        latest = this
    }

    fun close() { if (dialog.isShowing && !screen.isDestroyed) dialog.dismiss() }

    /** For tests. */
    internal val content: View get() = dialog.window!!.decorView

    internal companion object {
        const val SHEET_NIGHT = 0xFF2A2B2E.toInt()
        /** For tests. */
        var latest: Sheet? = null
    }
}
