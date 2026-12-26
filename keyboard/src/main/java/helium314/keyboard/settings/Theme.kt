// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import helium314.keyboard.keyboard.KeyboardLook
import helium314.keyboard.latin.settings.Settings

/** The settings look like the rest of the app, see [KeyboardLook]. */
@Composable
fun Theme(dark: Boolean = KeyboardLook.current.dark, content: @Composable () -> Unit) {
    val look = KeyboardLook.current
    fun Int.c() = Color(this)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val colorScheme = base.copy(
        primary = look.accent.c(), onPrimary = look.onAccent.c(),
        primaryContainer = look.tint.c(), onPrimaryContainer = look.accent.c(),
        secondary = look.accent.c(), onSecondary = look.onAccent.c(),
        secondaryContainer = look.tint.c(), onSecondaryContainer = look.accent.c(),
        tertiary = look.accent.c(), onTertiary = look.onAccent.c(),
        tertiaryContainer = look.tint.c(), onTertiaryContainer = look.accent.c(),
        background = look.screen.c(), onBackground = look.ink.c(), surface = look.screen.c(), onSurface = look.ink.c(),
        surfaceVariant = look.card.c(), onSurfaceVariant = look.muted.c(), surfaceTint = look.accent.c(),
        surfaceContainerLowest = look.screen.c(), surfaceContainerLow = look.card.c(), surfaceContainer = look.card.c(),
        surfaceContainerHigh = look.card.c(), surfaceContainerHighest = look.card.c(),
        surfaceBright = look.screen.c(), surfaceDim = look.card.c(),
        outline = look.muted.c(), outlineVariant = look.line.c(),
    )
    val context = LocalContext.current
    val font = remember { look.font(context)?.let { FontFamily(it) } }
    val strong = remember { look.strongFont(context)?.let { FontFamily(it) } }
    fun TextStyle.own(bold: Boolean = false) =
        if (!bold) copy(fontFamily = font ?: fontFamily)
        else if (strong != null) copy(fontFamily = strong, fontWeight = FontWeight.Normal) // the font itself is bold
        else copy(fontWeight = FontWeight.Bold)
    val material3 = Typography()
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(
            displayLarge = material3.displayLarge.own(), displayMedium = material3.displayMedium.own(),
            displaySmall = material3.displaySmall.own(), headlineLarge = material3.headlineLarge.own(),
            headlineMedium = material3.headlineMedium.own(), headlineSmall = material3.headlineSmall.own(),
            titleLarge = material3.titleLarge.own(true), titleMedium = material3.titleMedium.own(true),
            titleSmall = material3.titleSmall.own(true), bodyLarge = material3.bodyLarge.own(),
            bodyMedium = material3.bodyMedium.own(), bodySmall = material3.bodySmall.own(),
            labelLarge = material3.labelLarge.own(), labelMedium = material3.labelMedium.own(),
            labelSmall = material3.labelSmall.own()
        ),
        content = content
    )
}

/** Corner shape of the keyboard's keys, for fields that should match them. */
@Composable
fun keyCornerShape() = RoundedCornerShape((Settings.getValues().mKeyBorderRadius.takeIf { it >= 0f } ?: 8f).dp)
