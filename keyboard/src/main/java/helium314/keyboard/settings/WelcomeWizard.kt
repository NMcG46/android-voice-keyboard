// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import helium314.keyboard.settings.dictionaryPickerIntent
import helium314.keyboard.latin.dictionary.MainDictChoice
import helium314.keyboard.settings.dialogs.LeanTypeDictionarySection
import helium314.keyboard.settings.dialogs.DictionarySourceName
import helium314.keyboard.latin.utils.getActivity
import androidx.activity.compose.BackHandler
import helium314.keyboard.latin.common.LocaleUtils.localizedDisplayName
import java.io.File
import android.view.inputmethod.InputMethodSubtype
import androidx.compose.runtime.key
import helium314.keyboard.latin.common.LocaleUtils
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.utils.DictionaryInfoUtils
import helium314.keyboard.latin.utils.DownloadableDictionaryRow
import helium314.keyboard.latin.utils.getKnownDictionariesForLocale
import android.content.Context
import android.content.Intent
import android.provider.Settings as AndroidSettings
import helium314.keyboard.latin.settings.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.settings.dialogs.MultiListPickerDialog
import helium314.keyboard.settings.WithSmallTitle
import helium314.keyboard.latin.utils.SubtypeLocaleUtils.displayName
import helium314.keyboard.latin.utils.locale
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.preferences.LoadEmojiLibPreference
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.TextInputPreference
import kotlinx.coroutines.delay

@Composable
fun WelcomeWizard(
    close: () -> Unit,
    finish: () -> Unit
) {
    val ctx = LocalContext.current
    val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    fun determineStep(): Int = when {
        !UncachedInputMethodManagerUtils.isThisImeEnabled(ctx, imm) -> 1
        !UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm) -> 2
        else -> 3
    }
    var step by rememberSaveable { mutableIntStateOf(determineStep()) }
    val skip = close

    LaunchedEffect(step) {
        if (step == 2) {
            while (!UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm)) {
                delay(50)
            }
            step = 3
        }
    }
    val useWideLayout = isWideScreen()
    val appName = stringResource(ctx.applicationInfo.labelRes)
    
    @Composable fun bigText() {
        Text(
            stringResource(R.string.setup_steps_title, appName),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        )
    }

    @Composable
    fun Step(
        currentStep: Int,
        title: String,
        instruction: String,
        actionText: String,
        icon: Painter,
        action: () -> Unit,
        onBack: (() -> Unit)? = null,
        content: @Composable () -> Unit = {}
    ) {
        Column(Modifier.fillMaxSize()) {
            // Progress indicator
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (i in 1..3) {
                    Box(
                        modifier = Modifier
                            .height(6.dp)
                            .weight(1f)
                            .padding(horizontal = 4.dp)
                            .background(
                                if (i <= currentStep) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant,
                                androidx.compose.foundation.shape.CircleShape
                            )
                    )
                }
            }

            androidx.compose.material3.ElevatedCard(
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                Column(Modifier.padding(16.dp)) {
                    // keyed so that each page starts at its top
                    key(currentStep) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            Text(title, style = MaterialTheme.typography.titleLarge)
                            if (instruction.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(instruction, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(16.dp))
                            content()
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    // Action Buttons
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (onBack != null) {
                            androidx.compose.material3.FilledTonalButton(onClick = onBack) {
                                Text(stringResource(R.string.setup_step_previous))
                            }
                        } else {
                            androidx.compose.material3.TextButton(onClick = skip) {
                                Text(stringResource(R.string.setup_skip_action))
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        androidx.compose.material3.FilledTonalButton(onClick = action) {
                            Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp))
                            Text(actionText)
                        }
                    }
                }
            }
        }
    }

    @Composable fun steps() {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            step = determineStep()
        }
        when (step) {
            1 -> Step(
                1,
                stringResource(R.string.setup_step1_title, appName),
                stringResource(R.string.setup_step1_instruction, appName),
                stringResource(R.string.setup_step1_action),
                painterResource(R.drawable.ic_setup_key),
                { launcher.launch(Intent(AndroidSettings.ACTION_INPUT_METHOD_SETTINGS).addCategory(Intent.CATEGORY_DEFAULT)) },
            )
            2 -> Step(
                2,
                stringResource(R.string.setup_step2_title, appName),
                stringResource(R.string.setup_step2_instruction, appName),
                stringResource(R.string.setup_step2_action),
                painterResource(R.drawable.ic_setup_select),
                { imm.showInputMethodPicker() },
            )
            else -> Step(
                3,
                stringResource(R.string.settings_screen_appearance),
                "",
                stringResource(R.string.setup_finish_action),
                painterResource(R.drawable.ic_setup_check),
                finish,
            ) {
                SetupSettings(
                    Settings.PREF_THEME_STYLE,
                    Settings.PREF_THEME_COLORS,
                    Settings.PREF_THEME_KEY_BORDERS,
                    Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX,
                    Settings.PREF_SHOW_NUMBER_ROW,
                    Settings.PREF_VIBRATE_ON,
                    Settings.PREF_SOUND_ON,
                    Settings.PREF_AUTO_CORRECTION,
                )
            }
        }
    }
    Surface(color = MaterialTheme.colorScheme.background) {
        Box(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            if (useWideLayout)
                Row {
                    Box(Modifier.weight(0.4f).padding(end = 16.dp)) {
                        bigText()
                    }
                    Box(Modifier.weight(0.6f)) {
                        steps()
                    }
                }
            else
                Column {
                    bigText()
                    steps()
                }
        }
    }
}

/** the same preferences as on the settings screens, grouped on one background */
@Composable
private fun SetupSettings(vararg keys: String) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium)) {
        keys.forEach { SettingsActivity.settingsContainer[it]?.Preference() }
    }
}

@Preview
@Composable
private fun Preview() {
    Theme(previewDark) {
        Surface {
            WelcomeWizard({}) {  }
        }
    }
}

@Preview(
    device = "spec:orientation=landscape,width=400dp,height=780dp"
)
@Composable
private fun WidePreview() {
    Theme(previewDark) {
        Surface {
            WelcomeWizard({}) {  }
        }
    }
}
