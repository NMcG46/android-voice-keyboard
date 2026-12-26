// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * How the default theme and the keyboard's settings look. The app sets it before anything is shown, so the
 * keyboard always matches the rest of the app.
 */
class KeyboardLook(
    val accent: Int,
    /** text and icons on [accent] */
    val onAccent: Int,
    /** behind the keys */
    val keyboard: Int,
    val key: Int,
    /** shift, delete and the other side keys */
    val sideKey: Int,
    val ink: Int,
    val muted: Int,
    /** the settings screens */
    val screen: Int,
    val card: Int,
    val line: Int,
    val tint: Int,
    val dark: Boolean,
    val font: (Context) -> Typeface? = { null },
    /** the mic key, with its icon color */
    val mic: ((Context) -> Drawable)? = null,
    val onMic: Int = onAccent
) {
    companion object {
        @Volatile
        var current = KeyboardLook(
            accent = 0xFF6A4DF5.toInt(), onAccent = Color.WHITE, keyboard = 0xFFECEAF3.toInt(), key = Color.WHITE,
            sideKey = 0xFFDAD7E6.toInt(), ink = 0xFF16141F.toInt(), muted = 0xFF6B677A.toInt(),
            screen = Color.WHITE, card = 0xFFF6F5FA.toInt(), line = 0xFFE4E2EC.toInt(), tint = 0xFFEDE9FF.toInt(),
            dark = false
        )
    }
}
