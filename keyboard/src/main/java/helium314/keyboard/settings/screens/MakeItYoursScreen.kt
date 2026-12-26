// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.look.KeyboardFont
import helium314.keyboard.latin.look.ReadyLook
import helium314.keyboard.latin.look.SavedLook
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.getStringResourceOrName
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.Card
import helium314.keyboard.settings.ClosingLine
import helium314.keyboard.settings.NextScreenIcon
import helium314.keyboard.settings.OutlinedButton
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.jumpState
import helium314.keyboard.settings.jumpTarget
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SwitchPreference
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The parts of the page, with the settings each one shows. */
private enum class Part(@StringRes val title: Int, val settings: List<String>) {
    LOOKS(R.string.yours_looks, listOf(Settings.PREF_MY_LOOKS)),
    COLORS(R.string.menu_colors, listOf(SettingsWithoutKey.YOURS_COLORS)),
    LETTERS(R.string.yours_letters, listOf(Settings.PREF_LOOK_FONT, Settings.PREF_LOOK_FONT_WEIGHT, SettingsWithoutKey.YOURS_LETTER_SIZE)),
    KEYS(R.string.yours_keys, listOf(
        SettingsWithoutKey.YOURS_SHAPE, SettingsWithoutKey.YOURS_CORNERS, Settings.PREF_KEY_GAP_SIDE, Settings.PREF_KEY_GAP_ROW,
        Settings.PREF_KEY_DEPTH, Settings.PREF_KEY_OUTLINE, Settings.PREF_KEY_OPACITY
    )),
    SIZE(R.string.yours_size, listOf(SettingsWithoutKey.YOURS_HEIGHT)),
    TOOLBAR(R.string.settings_screen_toolbar, listOf(Settings.PREF_TOOLBAR_HEIGHT_SCALE, Settings.PREF_TOOLBAR_ICON_SCALE)),
}

/** Everything about the look on one page. The keyboard stays open below and shows each change right away. */
@Composable
fun MakeItYoursScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val target = jumpTarget()
    val jump = jumpState()
    var part by rememberSaveable { mutableStateOf(Part.LOOKS) }
    LaunchedEffect(target) {
        Part.entries.firstOrNull { target in it.settings }?.let { part = it }
        if (target != null) jump.done()
    }
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.yours_title), settings = emptyList()) {
        Column(Modifier.fillMaxSize()) {
            TryField()
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Part.entries.forEach { Choice(stringResource(it.title), it == part) { part = it } }
            }
            Column(Modifier.weight(1f).verticalScroll(remember(part) { androidx.compose.foundation.ScrollState(0) })) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        part.settings.forEach { SettingsActivity.settingsContainer[it]?.Preference() }
                        More(part, ctx)
                    }
                }
                ClosingLine()
            }
        }
    }
}

/** The settings with pages or dialogs of their own that belong here too. */
@Composable
private fun More(part: Part, ctx: Context) {
    @Composable
    fun page(@StringRes title: Int, destination: String) =
        Preference(name = stringResource(title), onClick = { SettingsDestination.navigateTo(destination) }) { NextScreenIcon() }

    @Composable
    fun size(@StringRes title: Int, key: String, default: Float, everything: Boolean) {
        val prefs = ctx.prefs()
        LiveSlider(stringResource(title), 0.6f..1.5f, default, { prefs.getFloat(key, default) }, { percent(it / default) }, everything = everything) {
            prefs.edit { putFloat(key, it) }
        }
    }

    @Composable
    fun show(vararg keys: String) = keys.forEach { SettingsActivity.settingsContainer[it]?.Preference() }

    when (part) {
        Part.LOOKS -> Unit
        Part.COLORS -> {
            show(SettingsWithoutKey.BACKGROUND_IMAGE)
            page(R.string.yours_more_colors, SettingsDestination.AppearanceTheme)
        }
        Part.LETTERS -> {
            // the same settings as in the list, but with sliders that show the change right away
            size(R.string.prefs_secondary_font_scale, Settings.PREF_SECONDARY_FONT_SCALE, Defaults.PREF_SECONDARY_FONT_SCALE, false)
            size(R.string.prefs_suggestion_font_scale, Settings.PREF_SUGGESTION_FONT_SCALE, Defaults.PREF_SUGGESTION_FONT_SCALE, true)
            show(SettingsWithoutKey.CUSTOM_FONT, Settings.PREF_SPACE_BAR_TEXT)
        }
        Part.KEYS -> show(Settings.PREF_ICON_STYLE, Settings.PREF_SHOW_HINTS)
        Part.SIZE -> {
            SwitchPreference(
                name = stringResource(R.string.number_row), key = Settings.PREF_SHOW_NUMBER_ROW, default = Defaults.PREF_SHOW_NUMBER_ROW
            ) { KeyboardSwitcher.getInstance().refreshLook(false) }
            page(R.string.yours_more_size, SettingsDestination.AppearanceSize)
        }
        Part.TOOLBAR -> page(R.string.yours_more_toolbar, SettingsDestination.Toolbar)
    }
}

/** Keeps the keyboard open, and takes what is typed to try it. */
@Composable
private fun TryField() {
    val ctx = LocalContext.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var text by rememberSaveable { mutableStateOf("") }
    val imm = remember { ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager }
    val ours = remember { UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm) }
    if (!ours) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Preference(
                name = stringResource(R.string.yours_other_keyboard),
                description = stringResource(R.string.yours_other_keyboard_summary),
                onClick = { imm.showInputMethodPicker() },
                icon = R.drawable.ic_ime_switcher
            )
        }
        return
    }
    LaunchedEffect(Unit) {
        delay(350) // after the page has slid in
        focus.requestFocus()
        keyboard?.show()
    }
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(focus),
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.surfaceContainer)
                    .border(BorderStroke(1.dp, colors.outlineVariant), RoundedCornerShape(22.dp)).padding(horizontal = 18.dp, vertical = 11.dp)
            ) {
                if (text.isEmpty()) Text(stringResource(R.string.yours_try), color = colors.onSurfaceVariant)
                field()
            }
        }
    )
}

@Composable
private fun Choice(name: String, picked: Boolean, font: FontFamily? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier.height(38.dp).clip(shape)
            .background(if (picked) colors.primary else colors.surfaceContainer)
            .border(1.dp, if (picked) Color.Transparent else colors.outlineVariant, shape)
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            name, color = if (picked) colors.onPrimary else colors.onSurface, maxLines = 1,
            style = MaterialTheme.typography.labelLarge.let { if (font != null) it.copy(fontFamily = font) else it }
        )
    }
}

@Composable
private fun Title(name: String) =
    Text(name, Modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium)

@Composable
private fun Choices(content: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp)
) { content() }

/** Runs again when a setting changes. */
@Composable
private fun changes(): Int {
    val flow = remember { MutableStateFlow(0) }
    return ((LocalContext.current.getActivity() as? SettingsActivity)?.prefChanged ?: flow).collectAsState().value
}

/** A slider in the row itself, so the keyboard stays in view and follows the finger. */
@Composable
private fun LiveSlider(
    title: String, range: ClosedFloatingPointRange<Float>, default: Float, read: () -> Float, words: (Float) -> String,
    step: Float = 0.05f, everything: Boolean = false, write: (Float) -> Unit
) {
    changes()
    val scope = rememberCoroutineScope()
    var moving by remember { mutableStateOf<Float?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val value = (moving ?: read()).coerceIn(range)
    fun set(new: Float) {
        val snapped = ((new / step).roundToInt() * step).coerceIn(range)
        if (snapped == value) return
        moving = snapped
        // the newest place of the finger, and not more often than the keyboard can follow
        if (job?.isActive != true) job = scope.launch {
            delay(if (everything) 90 else 16)
            moving?.let(write)
            KeyboardSwitcher.getInstance().refreshLook(everything)
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = {
                moving = null
                write(default)
                KeyboardSwitcher.getInstance().refreshLook(everything)
            }, enabled = value != default) {
                Icon(painterResource(R.drawable.ic_undo), stringResource(R.string.button_default), Modifier.size(18.dp))
            }
        }
        Slider(
            value = value, onValueChange = ::set, valueRange = range,
            // the open keyboard shows the result, so there is no number to look at, only one to hear
            modifier = Modifier.semantics { contentDescription = title; stateDescription = words(value) },
            onValueChangeFinished = {
                val last = moving
                job?.cancel()
                if (last != null) {
                    write(last)
                    KeyboardSwitcher.getInstance().refreshLook(everything)
                }
                moving = null
            }
        )
    }
}

private fun percent(value: Float) = "${(100 * value).roundToInt()}%"

private fun live(
    context: Context, key: String, @StringRes title: Int, default: Float, range: ClosedFloatingPointRange<Float>,
    words: (Float) -> String = ::percent, step: Float = 0.05f, everything: Boolean = false
) = Setting(context, key, title) {
    val prefs = LocalContext.current.prefs()
    LiveSlider(it.title, range, default, { prefs.getFloat(key, default) }, words, step, everything) { value ->
        prefs.edit { if (value == default) remove(key) else putFloat(key, value) }
    }
}

fun createMakeItYoursSettings(context: Context): List<Setting> {
    val dp = { value: Float -> if (value == 0f) context.getString(R.string.yours_none) else "%.1f".format(value).removeSuffix(".0").removeSuffix(",0") }
    return listOf(
        Setting(context, Settings.PREF_MY_LOOKS, R.string.yours_ready_looks) { ReadyLooks() },
        Setting(context, SettingsWithoutKey.YOURS_COLORS, R.string.yours_keyboard_colors) { KeyboardColors(it.title) },
        Setting(context, Settings.PREF_LOOK_FONT, R.string.yours_font) { Fonts(it.title) },
        Setting(context, Settings.PREF_LOOK_FONT_WEIGHT, R.string.yours_weight) { Weights(it.title) },
        Setting(context, SettingsWithoutKey.YOURS_LETTER_SIZE, R.string.yours_letter_size) {
            val prefs = LocalContext.current.prefs()
            LiveSlider(it.title, 0.6f..1.5f, Defaults.PREF_FONT_SCALE, { prefs.getFloat(Settings.PREF_FONT_SCALE, Defaults.PREF_FONT_SCALE) }, { percent(it / Defaults.PREF_FONT_SCALE) }) { value ->
                prefs.edit { putFloat(Settings.PREF_FONT_SCALE, value) }
            }
        },
        Setting(context, SettingsWithoutKey.YOURS_SHAPE, R.string.yours_shape) { Shapes(it.title) },
        Setting(context, SettingsWithoutKey.YOURS_CORNERS, R.string.yours_corners) {
            val prefs = LocalContext.current.prefs()
            LiveSlider(
                it.title, 0f..25f, Defaults.PREF_KEY_BORDER_RADIUS,
                { prefs.getFloat(Settings.PREF_KEY_BORDER_RADIUS, Defaults.PREF_KEY_BORDER_RADIUS) }, dp, 1f
            ) { value -> setCorners(prefs, value, onlyIfPicked = true) }
        },
        live(context, Settings.PREF_KEY_GAP_SIDE, R.string.yours_gap_side, Defaults.PREF_KEY_GAP_SIDE, 0f..3f),
        live(context, Settings.PREF_KEY_GAP_ROW, R.string.yours_gap_row, Defaults.PREF_KEY_GAP_ROW, 0f..2.5f),
        live(context, Settings.PREF_KEY_DEPTH, R.string.yours_depth, Defaults.PREF_KEY_DEPTH, 0f..4f, dp, 0.5f),
        live(context, Settings.PREF_KEY_OUTLINE, R.string.yours_outline, Defaults.PREF_KEY_OUTLINE, 0f..3f, dp, 0.5f),
        Setting(context, Settings.PREF_KEY_OPACITY, R.string.yours_opacity) {
            val prefs = LocalContext.current.prefs()
            // further to the right means more to see through
            LiveSlider(it.title, 0f..1f, 0f, { 1f - prefs.getFloat(it.key, Defaults.PREF_KEY_OPACITY) }, ::percent) { value ->
                prefs.edit { if (value == 0f) remove(it.key) else putFloat(it.key, 1f - value) }
            }
        },
        Setting(context, SettingsWithoutKey.YOURS_HEIGHT, R.string.yours_height) {
            val ctx = LocalContext.current
            val landscape = ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            LiveSlider(
                it.title, 0.6f..1.4f, Settings.defaultHeightScale(landscape), { Settings.getValues().mKeyboardHeightScale }, { percent(it / Settings.defaultHeightScale(landscape)) }, 0.02f
            ) { value -> Settings.getInstance().writeHeightScale(value) }
        },
        live(context, Settings.PREF_TOOLBAR_HEIGHT_SCALE, R.string.yours_toolbar_height, Defaults.PREF_TOOLBAR_HEIGHT_SCALE, 0.8f..1.5f, everything = true),
        live(context, Settings.PREF_TOOLBAR_ICON_SCALE, R.string.yours_toolbar_icons, Defaults.PREF_TOOLBAR_ICON_SCALE, 0.7f..1.4f),
    )
}

/** [onlyIfPicked]: enter and the side keys have a shape of their own until a shape for all keys was picked */
private fun setCorners(prefs: android.content.SharedPreferences, corner: Float, onlyIfPicked: Boolean) = prefs.edit {
    putFloat(Settings.PREF_KEY_BORDER_RADIUS, corner)
    listOf(Settings.PREF_KEY_BORDER_RADIUS_FUNCTIONAL, Settings.PREF_KEY_BORDER_RADIUS_ACTION).forEach {
        if (!onlyIfPicked || prefs.contains(it)) putFloat(it, corner)
    }
}

@Composable
private fun Shapes(title: String) {
    changes()
    val prefs = LocalContext.current.prefs()
    val borders = prefs.getBoolean(Settings.PREF_THEME_KEY_BORDERS, Defaults.PREF_THEME_KEY_BORDERS)
    val same = prefs.contains(Settings.PREF_KEY_BORDER_RADIUS_ACTION)
    val corner = prefs.getFloat(Settings.PREF_KEY_BORDER_RADIUS, Defaults.PREF_KEY_BORDER_RADIUS)
    fun pick(corner: Float?) {
        prefs.edit { putBoolean(Settings.PREF_THEME_KEY_BORDERS, corner != null) }
        if (corner != null && corner >= 0f) setCorners(prefs, corner, onlyIfPicked = false)
        else if (corner != null) prefs.edit {
            remove(Settings.PREF_KEY_BORDER_RADIUS); remove(Settings.PREF_KEY_BORDER_RADIUS_FUNCTIONAL); remove(Settings.PREF_KEY_BORDER_RADIUS_ACTION)
        }
        KeyboardSwitcher.getInstance().refreshLook(true)
    }
    Title(title)
    Choices {
        Choice(stringResource(R.string.shape_mixed), borders && !same) { pick(-1f) }
        Choice(stringResource(R.string.shape_square), borders && same && corner <= 2f) { pick(0f) }
        Choice(stringResource(R.string.shape_soft), borders && same && corner in 2.1f..9.9f) { pick(8f) }
        Choice(stringResource(R.string.shape_round), borders && same && corner in 10f..19.9f) { pick(15f) }
        Choice(stringResource(R.string.shape_pill), borders && same && corner >= 20f) { pick(25f) }
        Choice(stringResource(R.string.shape_none), !borders) { pick(null) }
    }
}

@Composable
private fun Fonts(title: String) {
    changes()
    val ctx = LocalContext.current
    val fonts = remember { KeyboardFont.available(ctx).map { it to it.typeface(ctx, Defaults.PREF_LOOK_FONT_WEIGHT)?.let(::FontFamily) } }
    val picked = KeyboardFont.picked(ctx)
    Title(title)
    Choices {
        fonts.forEach { (font, family) ->
            Choice(stringResource(font.title), font == picked, family) {
                ctx.prefs().edit { putString(Settings.PREF_LOOK_FONT, font.key) }
                fontChanged()
            }
        }
    }
}

@Composable
private fun Weights(title: String) {
    changes()
    val ctx = LocalContext.current
    val font = KeyboardFont.picked(ctx)
    val weight = ctx.prefs().getInt(Settings.PREF_LOOK_FONT_WEIGHT, Defaults.PREF_LOOK_FONT_WEIGHT)
    Title(title)
    Choices {
        listOfNotNull(
            // the only font every phone has light letters for
            if (font == KeyboardFont.PHONE) KeyboardFont.LIGHT to R.string.weight_light else null,
            Defaults.PREF_LOOK_FONT_WEIGHT to R.string.weight_normal,
            KeyboardFont.BOLD to R.string.weight_bold
        ).forEach { (value, name) ->
            Choice(stringResource(name), value == weight, font.typeface(ctx, value)?.let(::FontFamily)) {
                ctx.prefs().edit { putInt(Settings.PREF_LOOK_FONT_WEIGHT, value) }
                fontChanged()
            }
        }
    }
}

private fun fontChanged() {
    Settings.clearCachedTypeface()
    KeyboardSwitcher.getInstance().refreshLook(true)
}

@Composable
private fun KeyboardColors(title: String) {
    changes()
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val night = ResourceUtils.isNight(ctx.resources)
    val themes = remember(night) {
        (listOf(KeyboardTheme.THEME_APP) + KeyboardTheme.getAvailableDefaultColors(prefs, false) + KeyboardTheme.getExistingThemeNames(prefs)).distinct()
    }
    val picked = if (night) prefs.getString(Settings.PREF_THEME_COLORS_NIGHT, Defaults.PREF_THEME_COLORS_NIGHT)
        else prefs.getString(Settings.PREF_THEME_COLORS, Defaults.PREF_THEME_COLORS)
    Title(title)
    LazyRow(
        state = rememberLazyListState(themes.indexOf(picked).coerceAtLeast(0)),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(themes) { theme ->
            Sample(theme.getStringResourceOrName("theme_name_", ctx), theme, theme == picked) {
                prefs.edit { putString(Settings.PREF_THEME_COLORS, theme); putString(Settings.PREF_THEME_COLORS_NIGHT, theme) }
                KeyboardSwitcher.getInstance().refreshLook(true)
            }
        }
    }
}

@Composable
private fun ReadyLooks() {
    changes()
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    var mine by remember { mutableStateOf(SavedLook.mine(prefs)) }
    val now = SavedLook.now(prefs, "").values
    fun use(look: SavedLook) {
        look.use(prefs)
        fontChanged()
    }
    Title(stringResource(R.string.yours_ready_looks))
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(ReadyLook.entries) { look ->
            LookSample(stringResource(look.title), look.values, now == look.values) { use(SavedLook("", look.values)) }
        }
    }
    if (mine.isNotEmpty()) {
        Title(stringResource(R.string.yours_my_looks))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(mine) { look ->
                Box {
                    LookSample(look.name, look.values, now == look.values) { use(look) }
                    IconButton({ mine = mine - look; SavedLook.save(prefs, mine) }, Modifier.align(Alignment.TopEnd).offset(6.dp, (-6).dp).size(36.dp)) {
                        Box(Modifier.size(22.dp).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(11.dp)), Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.delete), Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
    }
    OutlinedButton(
        onClick = {
            val number = (mine.mapNotNull { it.name.substringAfterLast(' ').toIntOrNull() }.maxOrNull() ?: 0) + 1
            mine = mine + SavedLook.now(prefs, ctx.getString(R.string.yours_my_look, number))
            SavedLook.save(prefs, mine)
        },
        enabled = mine.none { it.values == now } && ReadyLook.entries.none { it.values == now },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) { Text(stringResource(R.string.yours_save_look)) }
}

@Composable
private fun LookSample(name: String, values: Map<String, Any>, picked: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val font = remember(values) {
        val font = KeyboardFont.entries.firstOrNull { it.key == values[Settings.PREF_LOOK_FONT] } ?: KeyboardFont.APP
        font.typeface(ctx, values[Settings.PREF_LOOK_FONT_WEIGHT] as? Int ?: Defaults.PREF_LOOK_FONT_WEIGHT)?.let(::FontFamily)
    }
    Sample(
        name, values[Settings.PREF_THEME_COLORS] as? String ?: Defaults.PREF_THEME_COLORS, picked, font,
        values[Settings.PREF_KEY_BORDER_RADIUS] as? Float ?: Defaults.PREF_KEY_BORDER_RADIUS,
        values[Settings.PREF_THEME_KEY_BORDERS] as? Boolean ?: true,
        values[Settings.PREF_KEY_DEPTH] as? Float ?: 0f, onClick
    )
}

/** A few keys in the colors and the shape. */
@Composable
private fun Sample(
    name: String, theme: String, picked: Boolean, font: FontFamily? = null, corner: Float = Defaults.PREF_KEY_BORDER_RADIUS,
    borders: Boolean = true, depth: Float = 0f, onClick: () -> Unit
) {
    val ctx = LocalContext.current
    val night = ResourceUtils.isNight(ctx.resources)
    val colors = remember(theme, night) { KeyboardTheme.getThemeColorsForPreview(theme, ctx, night) }
    fun color(type: ColorType) = Color(colors.get(type))
    val frame = RoundedCornerShape(16.dp)
    val shape = RoundedCornerShape((corner * 0.8f).dp)
    Column(Modifier.width(104.dp).clip(frame).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.fillMaxWidth().height(58.dp).clip(frame).background(color(ColorType.MAIN_BACKGROUND))
                .border(if (picked) 2.5.dp else 1.dp, if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, frame),
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("a", "b", "").forEach { letter ->
                val type = if (letter.isEmpty()) ColorType.ACTION_KEY_BACKGROUND else ColorType.KEY_BACKGROUND
                Box(Modifier.size(24.dp, 32.dp)) {
                    if (depth > 0f) Box(Modifier.fillMaxSize().offset(y = depth.dp).background(Color.Black.copy(alpha = 0.3f), shape))
                    Box(
                        Modifier.fillMaxSize().background(if (borders || letter.isEmpty()) color(type) else Color.Transparent, shape),
                        contentAlignment = Alignment.Center
                    ) { Text(letter, color = color(ColorType.KEY_TEXT), fontSize = 15.sp, fontFamily = font) }
                }
            }
        }
        Text(name, Modifier.padding(top = 5.dp, bottom = 3.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
