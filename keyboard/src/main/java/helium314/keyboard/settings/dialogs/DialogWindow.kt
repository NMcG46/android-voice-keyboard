// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.dialogs

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import helium314.keyboard.latin.R
import helium314.keyboard.settings.useFullRefreshRate

/**
 * The window of the settings dialogs: a card that slides up from the bottom, and stays above the keyboard, so a dialog with a text
 * field keeps its buttons visible. The dialog content must be able to shrink, by scrolling.
 * Of [properties], the dismiss and security settings are used.
 */
@Composable
fun DialogWindow(onDismissRequest: () -> Unit, properties: DialogProperties, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = properties.dismissOnBackPress,
            dismissOnClickOutside = properties.dismissOnClickOutside,
            securePolicy = properties.securePolicy,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        )
    ) {
        val view = LocalView.current
        DisposableEffect(Unit) {
            (view.parent as? DialogWindowProvider)?.window?.let {
                it.setWindowAnimations(R.style.SettingsSheetAnimation)
                it.useFullRefreshRate(view.context)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    // before Android 11 the keyboard insets are only reported to windows that resize for it
                    @Suppress("DEPRECATION")
                    it.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
            }
            onDispose { }
        }
        val dismiss by rememberUpdatedState(onDismissRequest)
        val dismissOnClickOutside by rememberUpdatedState(properties.dismissOnClickOutside)
        // the window covers the screen, so taps around the dialog don't count as outside of it by themselves
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { if (dismissOnClickOutside) dismiss() } }
                .safeDrawingPadding()
                .padding(10.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures { } }, // taps on the dialog itself stay in it
                propagateMinConstraints = true
            ) {
                content()
            }
        }
    }
}
