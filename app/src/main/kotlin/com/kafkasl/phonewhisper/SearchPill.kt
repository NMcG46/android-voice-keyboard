package com.kafkasl.phonewhisper

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.animation.doOnEnd

/** The search that floats at the bottom: a see-through pill that grows into the box to type in. */
@SuppressLint("ViewConstructor")
class SearchPill(ctx: Context, private val open: () -> Unit, private val typed: (String) -> Unit) : LinearLayout(ctx) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).toInt()
    private var typing = false
    private var grow: android.animation.ValueAnimator? = null

    val box = EditText(ctx).apply {
        hint = "Search"
        textSize = 16.5f
        typeface = Look.regular(ctx)
        background = null
        setPadding(0, 0, 0, 0)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { if (typing) typed(s.toString()) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        setOnEditorActionListener { _, _, _ -> hideKeys(); true }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), 0, dp(20), 0)
        addView(View(ctx).apply { background = Magnifier() }, LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
        addView(box, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        contentDescription = "Search settings"
        setOnClickListener { if (!typing) open() }
        rest()
        paint()
    }

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent) = !typing

    fun paint() {
        background = Look.box(context, if (Look.dark) 0xEB101113.toInt() else 0xF2FFFFFF.toInt(), HEIGHT / 2f, if (Look.dark) 0x40FFFFFF else 0x2612131A)
        box.setTextColor(Look.INK)
        box.setHintTextColor(if (typing) Look.MUTED else Look.INK)
    }

    private fun rest() {
        box.isFocusable = false
        box.isFocusableInTouchMode = false
        box.isCursorVisible = false
        box.isClickable = false
    }

    /** Grows into a box to type in, or shrinks back to the pill. */
    fun type(on: Boolean) {
        if (on == typing) return
        if (!on) hideKeys()
        typing = on
        if (on) {
            box.isFocusable = true
            box.isFocusableInTouchMode = true
            box.isCursorVisible = true
            box.requestFocus()
            box.post { box.context.getSystemService(InputMethodManager::class.java).showSoftInput(box, 0) }
        } else {
            box.setText("")
            rest()
            box.clearFocus()
        }
        paint()
        val full = (parent as? View)?.width?.minus(dp(32)) ?: return
        val to = if (on && full > 0) full else dp(WIDTH)
        grow?.cancel()
        grow = android.animation.ValueAnimator.ofInt(width.takeIf { it > 0 } ?: dp(WIDTH), to).apply {
            duration = Look.GLIDE_MS
            interpolator = Look.EASE
            addUpdateListener { layoutParams = layoutParams.apply { width = it.animatedValue as Int } }
            doOnEnd { grow = null }
            start()
        }
    }

    private fun hideKeys() { context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0) }

    fun place() = FrameLayout.LayoutParams(dp(WIDTH), dp(HEIGHT), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) }

    /** A ring and a handle in one stroke, violet at the top and blue at the bottom. */
    private class Magnifier : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

        override fun onBoundsChange(b: android.graphics.Rect) {
            paint.strokeWidth = b.width() * 0.13f
            paint.shader = LinearGradient(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
                intArrayOf(0xFFA472FF.toInt(), 0xFF4C7DFF.toInt(), 0xFF17B9D6.toInt()), floatArrayOf(0.1f, 0.55f, 1f), Shader.TileMode.CLAMP)
        }

        override fun draw(canvas: Canvas) {
            val s = bounds.width().toFloat()
            canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.drawCircle(s * 0.42f, s * 0.42f, s * 0.32f, paint)
            canvas.drawLine(s * 0.66f, s * 0.66f, s * 0.92f, s * 0.92f, paint)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    companion object {
        const val HEIGHT = 52
        private const val WIDTH = 138
        /** Space for it at the end of every page. */
        const val ROOM = HEIGHT + 20
    }
}
