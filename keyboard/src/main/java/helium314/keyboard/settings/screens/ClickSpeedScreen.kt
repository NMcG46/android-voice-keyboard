// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.sound.ClickSpeedTest
import helium314.keyboard.latin.sound.KeyClick
import helium314.keyboard.latin.sound.KeyClick.Way
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.Card
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.preferences.Preference

/** Finds out on this very phone which way of playing the click is the fastest, by the microphone or by ear. */
@Composable
fun ClickSpeedScreen(onClickBack: () -> Unit) {
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.click_speed),
        settings = emptyList(),
        headerContent = { ClickSpeed() },
    )
}

@Composable
private fun ClickSpeed() {
    val ctx = LocalContext.current
    val manager = remember { AudioAndHapticFeedbackManager.init(ctx); AudioAndHapticFeedbackManager.getInstance() }
    val main = remember { Handler(Looper.getMainLooper()) }
    var way by remember { mutableStateOf(Way.of(ctx.prefs().getString(Settings.PREF_KEYPRESS_SOUND_WAY, null))) }
    var running by remember { mutableStateOf<Way?>(null) }
    var times by remember { mutableStateOf(emptyMap<Way, Int?>()) }
    var message by remember { mutableStateOf<String?>(null) }

    fun use(new: Way) {
        way = new
        ctx.prefs().edit { putString(Settings.PREF_KEYPRESS_SOUND_WAY, new.key) }
        manager.prepareToTry()
    }
    fun find() {
        if (running != null) return
        if (KeyClick.headphonesConnected(ctx)) {
            message = ctx.getString(R.string.click_speed_headphones)
            return
        }
        running = Way.entries.first()
        message = null
        ClickSpeedTest.run(ctx, step = { main.post { running = it } }) { results ->
            main.post {
                running = null
                times = results.orEmpty().associate { it.way to it.ms }
                if (results != null) ctx.prefs().edit { putString(Settings.PREF_CLICK_SPEED_RESULT, ClickSpeedTest.summary(results)) }
                val best = results?.let(ClickSpeedTest::best)
                message = if (best == null) ctx.getString(R.string.click_speed_failed)
                    else ctx.getString(R.string.click_speed_done, ctx.getString(best.title))
                use(best ?: way)
            }
        }
    }
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) find() else message = ctx.getString(R.string.click_speed_mic)
    }
    LaunchedEffect(Unit) { manager.prepareToTry() }
    DisposableEffect(Unit) { onDispose { manager.doneTrying() } }

    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val now = running
        Preference(
            name = if (now == null) message ?: stringResource(R.string.click_speed_find)
                else stringResource(R.string.click_speed_running, now.ordinal + 1, Way.entries.size),
            description = stringResource(if (now == null) R.string.click_speed_find_summary else R.string.click_speed_running_summary),
            onClick = {
                if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) find()
                else askForMic.launch(Manifest.permission.RECORD_AUDIO)
            },
            icon = R.drawable.ic_keyboard_sound,
        )
    }
    Text(
        stringResource(R.string.click_speed_ways),
        Modifier.padding(start = 32.dp, end = 32.dp, top = 12.dp),
        style = MaterialTheme.typography.titleSmall,
    )
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column {
            Way.entries.forEach { entry ->
                Preference(
                    name = stringResource(entry.title),
                    description = times[entry]?.let { stringResource(R.string.click_speed_time, it) },
                    enabled = running == null,
                    onClick = { use(entry) },
                ) { RadioButton(selected = way == entry, onClick = null) }
            }
        }
    }
    Text(
        stringResource(R.string.click_speed_try),
        Modifier.padding(start = 32.dp, end = 32.dp, top = 12.dp),
        style = MaterialTheme.typography.titleSmall,
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        for ((index, name) in listOf("A", "S", "D", "F").withIndex()) {
            var down by remember { mutableStateOf(false) }
            Box(
                Modifier.weight(1f).height(96.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (down) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown()
                            // with the touch itself, exactly as on the keyboard
                            if (running == null)
                                manager.performAudioFeedback(KeyCode.NOT_SPECIFIED, HapticEvent.KEY_PRESS, index / 3f)
                            down = true
                            waitForUpOrCancellation()
                            down = false
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name, style = MaterialTheme.typography.titleLarge,
                    color = if (down) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
