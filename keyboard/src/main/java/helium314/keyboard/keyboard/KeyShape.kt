// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.ColorUtils
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Colors
import helium314.keyboard.latin.settings.SettingsValues

/** What the person adds to the keys: an edge below them that makes them look raised, and a line around them. */
class KeyShape(private val density: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun drawDepth(canvas: Canvas, width: Int, height: Int, radius: Float, look: SettingsValues, colors: Colors) {
        val dark = ColorUtils.calculateLuminance(colors.get(ColorType.MAIN_BACKGROUND) or Color.BLACK) < 0.25
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(((if (dark) 150 else 70) * look.mKeyOpacity).toInt(), 0, 0, 0)
        val depth = look.mKeyDepth * density
        canvas.drawRoundRect(0f, depth, width.toFloat(), height + depth, radius, radius, paint)
    }

    fun drawOutline(canvas: Canvas, width: Int, height: Int, radius: Float, look: SettingsValues, colors: Colors) {
        val line = look.mKeyOutline * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = line
        paint.color = ColorUtils.setAlphaComponent(colors.get(ColorType.KEY_TEXT), 110)
        val inset = line / 2
        val corner = (radius - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, corner, corner, paint)
    }
}
