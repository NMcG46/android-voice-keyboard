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
    val accent: Int = 0xFF1459E0.toInt(),
    /** text and icons on [accent] */
    val onAccent: Int = Color.WHITE,
    /** behind the keys */
    val keyboard: Int = 0xFFE6E9F0.toInt(),
    val key: Int = Color.WHITE,
    /** shift, delete and the other side keys */
    val sideKey: Int = 0xFFD3D8E4.toInt(),
    /** the enter key */
    val action: Int = 0xFFA8C8FB.toInt(),
    val onAction: Int = 0xFF062D6E.toInt(),
    /** in dp */
    val keyCorner: Float = 7f,
    val ink: Int = 0xFF12131A.toInt(),
    val muted: Int = 0xFF606675.toInt(),
    /** the settings screens */
    val screen: Int = 0xFFF4F5F8.toInt(),
    val card: Int = Color.WHITE,
    val line: Int = 0xFFE1E4EC.toInt(),
    val tint: Int = 0xFFE2EBFF.toInt(),
    /** buttons and switches that are on, from left to right */
    val fill: IntArray = intArrayOf(accent),
    /** a switch that is off */
    val off: Int = 0xFFC3C9D6.toInt(),
    val danger: Int = 0xFFD42C48.toInt(),
    /** what slides up instead of a dialog */
    val sheet: Int = card,
    val dark: Boolean = false,
    val font: (Context) -> Typeface? = { null },
    val strongFont: (Context) -> Typeface? = { null },
    /** the mic key, with its icon color */
    val mic: ((Context) -> Drawable)? = null,
    /** the same while the words are being finished */
    val micFinishing: ((Context) -> Drawable)? = null,
    val onMic: Int = ink,
    /** the same look for the phone's dark mode */
    val night: KeyboardLook? = null
) {
    fun at(night: Boolean) = if (night) this.night ?: this else this

    companion object {
        @Volatile
        var current = KeyboardLook()

        /** The light or dark the person picked in the app, or null to follow the phone. */
        @Volatile
        var picked: () -> Boolean? = { null }
    }
}
