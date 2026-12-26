// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import android.view.Window
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.keyboard.KeyboardLook
import helium314.keyboard.latin.R

/*
 * The pieces of the settings screens. They look and move like the ones of the app's own screens, and have the
 * names and parameters of the Material ones they stand in for.
 */

/** The look the settings are shown in, light or dark. */
val LocalLook = staticCompositionLocalOf { KeyboardLook.current }

val CARD_CORNER = 28.dp
val BUTTON_CORNER = 26.dp
val SHEET_CORNER = 30.dp
private val EASE = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private const val QUICK_MS = 180

/** Buttons and switches that are on. */
@Composable
fun fillBrush(): Brush = LocalLook.current.fill.let { colors ->
    if (colors.size > 1) Brush.horizontalGradient(colors.map(::Color)) else SolidColor(Color(colors[0]))
}

/** The thin line above a row of a card. On the first row it falls together with the card's own edge. */
@Composable
fun Modifier.rowLine(): Modifier {
    val color = MaterialTheme.colorScheme.outlineVariant
    return drawBehind {
        drawRect(color, Offset(16.dp.toPx(), 0f), Size(size.width - 32.dp.toPx(), 1.dp.toPx()))
    }
}

/** One row of a list that is drawn as a card: only the first and last row have corners. */
@Composable
fun Modifier.cardPiece(first: Boolean, last: Boolean): Modifier {
    val line = MaterialTheme.colorScheme.outlineVariant
    val top = if (first) CARD_CORNER else 0.dp
    val bottom = if (last) CARD_CORNER else 0.dp
    return clip(RoundedCornerShape(top, top, bottom, bottom))
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .drawWithContent {
            drawContent()
            val width = 1.dp.toPx()
            val corner = CARD_CORNER.toPx()
            // the edges of the neighbor rows' sides fall outside of this row
            val from = if (first) width / 2 else -2 * corner
            val to = if (last) size.height - width / 2 else size.height + 2 * corner
            drawRoundRect(line, Offset(width / 2, from), Size(size.width - width, to - from), CornerRadius(corner - width / 2), Stroke(width))
        }
}

@Composable
fun Card(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(CARD_CORNER),
    colors: CardColors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border: BorderStroke? = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    content: @Composable ColumnScope.() -> Unit
) = androidx.compose.material3.Card(modifier, shape, colors, border = border, content = content)

@Composable
fun Card(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(CARD_CORNER),
    colors: CardColors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border: BorderStroke? = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    content: @Composable ColumnScope.() -> Unit
) = androidx.compose.material3.Card(onClick, modifier, enabled, shape, colors, border = border, content = content)

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val thumb by animateDpAsState(if (checked) 21.dp else 3.dp, tween(QUICK_MS, easing = EASE), label = "thumb")
    val on by animateFloatAsState(if (checked) 1f else 0f, tween(QUICK_MS, easing = EASE), label = "track")
    Box(
        modifier
            .then(
                if (onCheckedChange == null) Modifier
                else Modifier.minimumInteractiveComponentSize().toggleable(checked, remember { MutableInteractionSource() }, null, enabled, Role.Switch, onCheckedChange)
            )
            .alpha(if (enabled) 1f else 0.4f)
            .size(46.dp, 28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(LocalLook.current.off))
            .background(fillBrush(), alpha = on)
    ) {
        Box(Modifier.offset(x = thumb, y = 3.dp).size(22.dp).background(Color.White, CircleShape))
    }
}

/** A round mark that fills when its choice is picked. */
@Composable
fun RadioButton(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .then(
                if (onClick == null) Modifier
                else Modifier.minimumInteractiveComponentSize().selectable(selected, remember { MutableInteractionSource() }, null, enabled, Role.RadioButton, onClick)
            )
            .alpha(if (enabled) 1f else 0.4f)
            .size(24.dp)
            .then(
                if (selected) Modifier.background(fillBrush(), CircleShape)
                else Modifier.border(1.5.dp, Color(LocalLook.current.off), CircleShape)
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) Icon(painterResource(R.drawable.ic_setup_check), null, Modifier.size(16.dp), Color.White)
    }
}

/** The main button. [colors] replaces the gradient, for example for deleting something. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = BUTTON_PADDING,
    content: @Composable RowScope.() -> Unit
) = PlainButton(
    onClick, modifier, enabled, colors?.let { SolidColor(it.containerColor) } ?: fillBrush(),
    colors?.contentColor ?: Color.White, contentPadding, 48.dp, content
)

/** The button next to the main one. */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = BUTTON_PADDING,
    contentColor: Color = Color.Unspecified,
    content: @Composable RowScope.() -> Unit
) {
    val look = LocalLook.current
    val color = if (contentColor != Color.Unspecified) contentColor else Color(if (look.dark) look.ink else look.accent)
    PlainButton(onClick, modifier, enabled, SolidColor(Color(look.tint)), color, contentPadding, 48.dp, content)
}

/** A button that is only its words. */
@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    PlainButton(onClick, modifier, enabled, SolidColor(Color.Transparent), MaterialTheme.colorScheme.primary, PaddingValues(horizontal = 12.dp), 40.dp, content)

private val BUTTON_PADDING = PaddingValues(horizontal = 18.dp, vertical = 8.dp)

@Composable
private fun PlainButton(
    onClick: () -> Unit, modifier: Modifier, enabled: Boolean, fill: Brush, words: Color, padding: PaddingValues, height: Dp,
    content: @Composable RowScope.() -> Unit
) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(if (pressed) 90 else QUICK_MS, easing = EASE), label = "press")
    val shape = RoundedCornerShape(BUTTON_CORNER)
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(fill, shape)
            .clickable(touch, androidx.compose.material3.ripple(), enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minWidth = 48.dp, minHeight = height)
            .padding(padding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CompositionLocalProvider(LocalContentColor provides words) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

/** The name of a page, with a way back. */
@Composable
fun Header(title: @Composable () -> Unit, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BackButton(back)
        Box(Modifier.weight(1f).padding(horizontal = 12.dp).semantics { heading() }) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                ProvideTextStyle(headerStyle()) { title() }
            }
        }
        actions()
    }
}

@Composable
fun headerStyle() = MaterialTheme.typography.titleLarge.copy(fontSize = 23.sp, lineHeight = 28.sp, letterSpacing = (-0.4).sp)

/** The phone's full refresh rate, for smooth motion. */
fun Window.useFullRefreshRate(context: Context) {
    @Suppress("DEPRECATION")
    val rate = (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay
        ?.supportedModes?.maxOfOrNull { it.refreshRate } ?: return
    if (rate > 60f && attributes.preferredRefreshRate != rate) attributes = attributes.apply { preferredRefreshRate = rate }
}
