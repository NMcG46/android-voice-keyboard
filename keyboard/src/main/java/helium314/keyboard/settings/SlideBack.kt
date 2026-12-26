// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.annotation.SuppressLint
import androidx.activity.BackEventCompat
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.settings.getTransitionAnimationScale
import kotlinx.coroutines.launch

/*
 * Pages slide in from the right and back out again, over the page below, which moves a little. The finger can pull
 * a page back from anywhere on it, or from the edge like everywhere in Android, and the page stays under the finger.
 */

private const val BELOW = 0.28f // how far to the left the page below starts
private const val LEAVES_AT = 0.4f // of the width
private val FLICK = 350.dp // a second

@Composable
fun rememberSlides(): Slides {
    val scale = getTransitionAnimationScale(LocalContext.current)
    return remember(scale) { Slides(scale) }
}

class Slides(scale: Float) {
    private val open: AnimationSpec<IntOffset> = tween((320 * scale).toInt(), easing = CubicBezierEasing(0.2f, 0.9f, 0.2f, 1f))
    /** linear, or the page would not be where the finger is */
    private val back: AnimationSpec<IntOffset> = tween((220 * scale).toInt(), easing = LinearEasing)

    @Suppress("UNCHECKED_CAST")
    private fun AnimationSpec<IntOffset>.finite() = this as androidx.compose.animation.core.FiniteAnimationSpec<IntOffset>

    fun enter() = slideInHorizontally(open.finite()) { it }
    fun exit() = slideOutHorizontally(open.finite()) { (-it * BELOW).toInt() }
    fun popEnter() = slideInHorizontally(back.finite()) { (-it * BELOW).toInt() }
    fun popExit() = slideOutHorizontally(back.finite()) { it }

    fun transform(goingBack: Boolean): ContentTransform =
        (if (goingBack) popEnter() togetherWith popExit() else enter() togetherWith exit())
            .apply { targetContentZIndex = if (goingBack) -1f else 1f }
}

/**
 * Lets the finger pull the page inside back from anywhere on it. It tells Android's own back what the finger does.
 * When the page is the first one, [enabled] is false and pulling moves all of it aside to [leave].
 */
@SuppressLint("VisibleForTests")
@Composable
fun PullBack(enabled: Boolean, leave: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val flick = with(LocalDensity.current) { FLICK.toPx() }
    var width by remember { mutableFloatStateOf(1f) }
    var pulled by remember { mutableFloatStateOf(0f) }
    var pulling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val aside = remember { Animatable(0f) }
    fun event() = BackEventCompat(pulled, 0f, (pulled / width).coerceIn(0f, 1f), BackEventCompat.EDGE_LEFT)
    Box(
        Modifier.fillMaxSize().onSizeChanged { width = it.width.coerceAtLeast(1).toFloat() }.draggable(
            state = rememberDraggableState { delta ->
                pulled += delta
                if (!enabled) {
                    scope.launch { aside.snapTo(pulled.coerceAtLeast(0f)) }
                    return@rememberDraggableState
                }
                if (!pulling && pulled > 0f) {
                    pulling = true
                    dispatcher?.dispatchOnBackStarted(event())
                }
                if (pulling) dispatcher?.dispatchOnBackProgressed(event())
            },
            orientation = Orientation.Horizontal,
            enabled = enabled || leave != null,
            onDragStarted = { pulled = 0f },
            onDragStopped = { speed ->
                if (!enabled) {
                    if (speed > flick && pulled > 0f || pulled > width * LEAVES_AT && speed > -flick) {
                        aside.animateTo(width, tween(160, easing = LinearEasing))
                        leave?.invoke()
                    } else aside.animateTo(0f, tween(220))
                }
                if (pulling) {
                    pulling = false
                    if (speed > flick || pulled > width * LEAVES_AT && speed > -flick) dispatcher?.onBackPressed()
                    else dispatcher?.dispatchOnBackCancelled()
                }
            }
        ).graphicsLayer { translationX = aside.value },
        content = content
    )
}
