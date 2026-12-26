/*
 * Copyright (C) 2021 The Android Open Source Project
 * parts taken from Material3 AlertDialog.kt
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */
package helium314.keyboard.settings.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import helium314.keyboard.settings.Button
import helium314.keyboard.settings.OutlinedButton
import helium314.keyboard.settings.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import helium314.keyboard.settings.Theme
import helium314.keyboard.settings.previewDark

@Composable
private fun ButtonText(text: String) = Text(text, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)

@Composable
fun ThreeButtonAlertDialogContent(
    onDismissRequest: () -> Unit,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
    scrollContent: Boolean = false,
    onNeutral: () -> Unit = { },
    checkOk: () -> Boolean = { true },
    confirmButtonText: String? = stringResource(android.R.string.ok),
    cancelButtonText: String? = null,
    neutralButtonText: String? = null,
    confirmButtonColor: Color = Color.Unspecified, // for destructive actions
    dismissOnConfirm: Boolean = true, // false when confirming opens something inside this dialog
) {
    PreferenceDialogContent(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        titleComposable = title,
        icon = icon,
        scrollContent = scrollContent,
        content = content,
        buttons = {
            if (neutralButtonText != null || confirmButtonText != null || cancelButtonText != null) {
                Column(Modifier.fillMaxWidth()) {
                    if (neutralButtonText != null)
                        TextButton(onClick = onNeutral, modifier = Modifier.fillMaxWidth()) { ButtonText(neutralButtonText) }
                    if (cancelButtonText != null || confirmButtonText != null)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (cancelButtonText != null)
                                OutlinedButton(onClick = onDismissRequest, modifier = Modifier.weight(1f)) { ButtonText(cancelButtonText) }
                            val confirm = { onConfirmed(); if (dismissOnConfirm) onDismissRequest() }
                            if (confirmButtonText != null && confirmButtonColor == Color.Unspecified)
                                Button(onClick = confirm, modifier = Modifier.weight(1f), enabled = checkOk()) { ButtonText(confirmButtonText) }
                            else if (confirmButtonText != null)
                                OutlinedButton(onClick = confirm, modifier = Modifier.weight(1f), enabled = checkOk(), contentColor = confirmButtonColor) {
                                    ButtonText(confirmButtonText)
                                }
                        }
                }
            }
        }
    )
}

@Composable
fun ThreeButtonAlertDialog(
    onDismissRequest: () -> Unit,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
    scrollContent: Boolean = false,
    onNeutral: () -> Unit = { },
    checkOk: () -> Boolean = { true },
    confirmButtonText: String? = stringResource(android.R.string.ok),
    cancelButtonText: String? = null,
    neutralButtonText: String? = null,
    confirmButtonColor: Color = Color.Unspecified, // for destructive actions
    dismissOnConfirm: Boolean = true, // false when confirming opens something inside this dialog
    reducePadding: Boolean = false,
    properties: DialogProperties = DialogProperties()
) {
    DialogWindow(
        onDismissRequest = onDismissRequest,
        properties = properties
    ) {
        ThreeButtonAlertDialogContent(
            onDismissRequest = onDismissRequest,
            onConfirmed = onConfirmed,
            modifier = modifier,
            icon = icon,
            title = title,
            content = content,
            scrollContent = scrollContent,
            onNeutral = onNeutral,
            checkOk = checkOk,
            confirmButtonText = confirmButtonText,
            cancelButtonText = cancelButtonText,
            neutralButtonText = neutralButtonText,
            confirmButtonColor = confirmButtonColor,
            dismissOnConfirm = dismissOnConfirm
        )
    }
}

@Preview
@Composable
private fun Preview() {
    Theme(previewDark) {
        ThreeButtonAlertDialog(
            onDismissRequest = {},
            onConfirmed = { },
            content = { Text("hello") },
            title = { Text("title") },
            neutralButtonText = "Default"
        )
    }
}
