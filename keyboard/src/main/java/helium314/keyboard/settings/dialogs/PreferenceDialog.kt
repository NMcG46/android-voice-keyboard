// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import helium314.keyboard.settings.LocalLook
import helium314.keyboard.settings.SHEET_CORNER

@Composable
fun PreferenceDialogContent(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    titleComposable: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    scrollContent: Boolean = false,
    buttons: @Composable (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    DisposableEffect(Unit) {
        onDispose {
            keyboardController?.hide()
            focusManager.clearFocus()
        }
    }

    // in landscape the full spacing leaves little room for the content
    val short = LocalConfiguration.current.screenHeightDp < 500

    Box(
        modifier = modifier.widthIn(min = 280.dp, max = 560.dp),
        propagateMinConstraints = true
    ) {
        Surface(
            shape = RoundedCornerShape(SHEET_CORNER),
            color = Color(LocalLook.current.sheet),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = if (short) 8.dp else 16.dp)) {
                Box(
                    Modifier
                        .padding(bottom = if (short) 6.dp else 12.dp)
                        .align(Alignment.CenterHorizontally)
                        .size(36.dp, 4.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
                )
                if (title != null || titleComposable != null || icon != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (short) 6.dp else 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            icon?.let {
                                Box(modifier = Modifier.padding(end = 12.dp)) {
                                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                                        it()
                                    }
                                }
                            }
                            if (titleComposable != null) {
                                CompositionLocalProvider(
                                    LocalTextStyle provides MaterialTheme.typography.titleLarge,
                                    LocalContentColor provides MaterialTheme.colorScheme.onSurface
                                ) {
                                    titleComposable()
                                }
                            } else if (title != null) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                content?.let {
                    CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyMedium) {
                        if (scrollContent) {
                            val scrollState = rememberScrollState()
                            Box(
                                Modifier
                                    .weight(weight = 1f, fill = false)
                                    .padding(bottom = if (buttons == null) 0.dp else if (short) 4.dp else 16.dp)
                                    .verticalScroll(scrollState)
                            ) {
                                it()
                            }
                        } else {
                            Box(
                                Modifier
                                    .weight(weight = 1f, fill = false)
                                    .padding(bottom = if (buttons == null) 0.dp else if (short) 4.dp else 16.dp)
                            ) {
                                it()
                            }
                        }
                    }
                }

                buttons?.let {
                    it()
                }
            }
        }
    }
}

@Composable
fun PreferenceDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    titleComposable: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    scrollContent: Boolean = false,
    properties: DialogProperties = DialogProperties(),
    buttons: @Composable (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
) {
    DialogWindow(
        onDismissRequest = onDismissRequest,
        properties = properties
    ) {
        PreferenceDialogContent(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            title = title,
            titleComposable = titleComposable,
            icon = icon,
            scrollContent = scrollContent,
            buttons = buttons,
            content = content
        )
    }
}
