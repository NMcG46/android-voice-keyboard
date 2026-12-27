// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.FloatingKeyboardManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.gif.Klipy
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.translate.Translate
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.prefs

/** What the keyboard's menu can hold. The order is the one a new user sees. */
enum class MenuTile(val key: ToolbarKey?, @StringRes val label: Int, @DrawableRes val icon: Int = 0) {
    SETTINGS(ToolbarKey.SETTINGS, R.string.settings),
    CLIPBOARD(ToolbarKey.CLIPBOARD, R.string.clipboard),
    LAST_TYPED(null, R.string.menu_last_typed, R.drawable.ic_keyboard_last_typed),
    GIF(ToolbarKey.GIF, R.string.menu_gif),
    TRANSLATE(null, R.string.translate, R.drawable.ic_translate_rounded),
    SIZE(null, R.string.menu_size, R.drawable.ic_keyboard_size),
    COLORS(null, R.string.menu_colors, R.drawable.ic_keyboard_colors),
    SOUND(null, R.string.menu_sound, R.drawable.ic_keyboard_sound),
    VIBRATION(null, R.string.menu_vibration, R.drawable.ic_keyboard_vibration),
    NUMBER_ROW(null, R.string.menu_number_row, R.drawable.ic_keyboard_number_row),
    ONE_HANDED(ToolbarKey.ONE_HANDED, R.string.menu_one_handed),
    FLOATING(ToolbarKey.FLOATING, R.string.menu_floating),
    TEXT_EDIT(ToolbarKey.TEXT_EDIT, R.string.text_edit),
    NUMPAD(ToolbarKey.NUMPAD, R.string.menu_number_pad),
    EMOJI(ToolbarKey.EMOJI, R.string.menu_emoji),
    AUTOCORRECT(ToolbarKey.AUTOCORRECT, R.string.autocorrect),
    INCOGNITO(ToolbarKey.INCOGNITO, R.string.menu_incognito),
    TOUCHPAD(ToolbarKey.TOUCHPAD, R.string.touchpad),
    SPLIT(ToolbarKey.SPLIT, R.string.split),
    REDO(ToolbarKey.REDO, R.string.redo);

    /** these only switch something, so the menu stays open and shows the new state */
    val staysOpen get() = this == AUTOCORRECT || this == INCOGNITO || this == SOUND || this == VIBRATION

    companion object {
        val available get() = entries.filter { it != GIF || Klipy.isAvailable }

        /** Puts a [tile] that is new in this version into a menu that was rearranged before. */
        fun addNew(prefs: SharedPreferences, tile: MenuTile) {
            val saved = prefs.getString(Settings.PREF_MENU_TILES, null)?.split(",") ?: return
            if (tile.name !in saved) prefs.edit { putString(Settings.PREF_MENU_TILES, (saved.take(4) + tile.name + saved.drop(4)).joinToString(",")) }
        }
        private val shownByDefault get() = available - setOf(TOUCHPAD, SPLIT, REDO)

        fun shown(prefs: SharedPreferences): List<MenuTile> =
            prefs.getString(Settings.PREF_MENU_TILES, null)
                ?.split(",")?.mapNotNull { name -> available.firstOrNull { it.name == name } }?.distinct()
                ?.takeIf { it.isNotEmpty() }
                ?: shownByDefault

        fun save(prefs: SharedPreferences, tiles: List<MenuTile>) =
            prefs.edit { putString(Settings.PREF_MENU_TILES, tiles.joinToString(",") { it.name }) }
    }
}

/** The panel of large tiles behind the toolbar's grid button. It covers the keys, and can resize the keyboard. */
class KeyboardMenuView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    /** While this is on, the keyboard is rebuilt below the panel and the panel must stay. */
    var isResizing = false
        private set

    var onVisibilityChange: ((Boolean) -> Unit)? = null

    private val colors get() = Settings.getValues().mColors
    private val ink get() = colors.get(ColorType.KEY_TEXT)
    private val muted get() = colors.get(ColorType.KEY_HINT_TEXT)
    private val prefs get() = context.prefs()
    private var page = 0

    init {
        isClickable = true // touches must not reach the keys below
    }

    fun open() {
        isResizing = false
        page = 0
        showTiles()
        visibility = VISIBLE
        val duration = Settings.getAnimationDuration(140)
        if (duration > 0L) {
            alpha = 0f
            translationY = 12f.dp
            animate().alpha(1f).translationY(0f).setDuration(duration).setInterpolator(EASE).withLayer().start()
        }
    }

    fun close() {
        removeCallbacks(buildKeys)
        stopTranslating?.run()
        stopTranslating = null
        if (isResizing && wantedScale > 0f) setScale(wantedScale)
        isResizing = false
        animate().cancel()
        alpha = 1f
        translationY = 0f
        visibility = GONE
        removeAllViews()
    }

    override fun setVisibility(visibility: Int) {
        val changed = visibility != this.visibility
        super.setVisibility(visibility)
        if (changed) onVisibilityChange?.invoke(visibility == VISIBLE)
    }

    // ---- tiles ----

    private fun showTiles() {
        stopTranslating?.run()
        stopTranslating = null
        removeAllViews()
        setBackgroundColor(colors.get(ColorType.MAIN_BACKGROUND))
        val pages = MenuTile.shown(prefs).chunked(TILES_PER_PAGE)
        val column = column()

        val dots = LinearLayout(context).apply { gravity = Gravity.CENTER }
        fun markPage(position: Int) {
            page = position
            for (i in 0 until dots.childCount) dots.getChildAt(i).background = pill(if (i == position) ink else ColorUtils.setAlphaComponent(ink, 0x40))
        }
        pages.indices.forEach { _ ->
            dots.addView(View(context), LinearLayout.LayoutParams(6.dp, 6.dp).apply { marginStart = 3.dp; marginEnd = 3.dp })
        }

        val pager = ViewPager2(context).apply {
            adapter = Pages(pages)
            setCurrentItem(page.coerceAtMost(pages.lastIndex), false)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = markPage(position)
            })
        }
        column.addView(pager, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = FrameLayout(context)
        if (pages.size > 1) bottom.addView(dots, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val edit = ImageView(context).apply {
            setImageResource(R.drawable.ic_edit)
            setColorFilter(ink)
            setPadding(0, 7.dp, 0, 7.dp)
            background = pressable(outline())
            contentDescription = context.getString(R.string.menu_rearrange)
            onTap { showEditor() }
        }
        bottom.addView(edit, LayoutParams(56.dp, 32.dp, Gravity.END or Gravity.CENTER_VERTICAL))
        column.addView(bottom, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 40.dp).apply { marginStart = 6.dp; marginEnd = 6.dp })
        addView(column)
        markPage(page.coerceAtMost(pages.lastIndex))
    }

    private inner class Pages(val pages: List<List<MenuTile>>) : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = pages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val rows = holder.itemView as LinearLayout
            rows.removeAllViews()
            for (row in 0 until ROWS) {
                val line = LinearLayout(context)
                for (place in 0 until COLUMNS) {
                    val tile = pages[position].getOrNull(row * COLUMNS + place)
                    val view = if (tile == null) View(context) else tileView(tile, isOn(tile)).apply { onTap { run(tile) } }
                    line.addView(view, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { setMargins(5.dp, 5.dp, 5.dp, 5.dp) })
                }
                rows.addView(line, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            }
        }
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private fun tileView(tile: MenuTile, on: Boolean) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(18.dp, 0, 12.dp, 0)
        val fill = if (on) colors.get(ColorType.ACTION_KEY_BACKGROUND) else colors.get(ColorType.KEY_BACKGROUND)
        val content = if (on) colors.get(ColorType.ACTION_KEY_ICON) else ink
        background = pressable(pill(fill))
        addView(ImageView(context).apply {
            setImageDrawable(icon(tile))
            setColorFilter(content)
        }, LinearLayout.LayoutParams(22.dp, 22.dp).apply { marginEnd = 14.dp })
        addView(label(context.getString(tile.label), 15f, content), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        contentDescription = context.getString(tile.label)
        if (tile in SWITCHES) ViewCompat.setStateDescription(this, context.getString(if (on) R.string.menu_on else R.string.menu_off))
    }

    private fun icon(tile: MenuTile): Drawable? =
        if (tile.key == null) ContextCompat.getDrawable(context, tile.icon)?.mutate()
        else KeyboardIconsSet.instance.getNewDrawable(tile.key.name, context)

    private fun isOn(tile: MenuTile): Boolean {
        val values = Settings.getValues()
        return when (tile) {
            MenuTile.SOUND -> prefs.getBoolean(Settings.PREF_SOUND_ON, Defaults.PREF_SOUND_ON)
            MenuTile.VIBRATION -> prefs.getBoolean(Settings.PREF_VIBRATE_ON, Defaults.PREF_VIBRATE_ON)
            MenuTile.NUMBER_ROW -> values.mShowsNumberRow
            MenuTile.ONE_HANDED -> values.mOneHandedModeEnabled
            MenuTile.FLOATING -> FloatingKeyboardManager.isFloatingMode(context)
            MenuTile.AUTOCORRECT -> values.mAutoCorrectionEnabledPerUserSettings
            MenuTile.INCOGNITO -> prefs.getBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, Defaults.PREF_ALWAYS_INCOGNITO_MODE)
            MenuTile.SPLIT -> values.mIsSplitKeyboardEnabled
            else -> false
        }
    }

    private fun run(tile: MenuTile) {
        val switcher = KeyboardSwitcher.getInstance()
        when (tile) {
            MenuTile.SIZE -> showSize()
            MenuTile.LAST_TYPED -> showLastTyped()
            MenuTile.TRANSLATE -> showTranslate()
            MenuTile.COLORS -> {
                switcher.closeMenu()
                switcher.latinIME?.launchSettings("make_it_yours")
            }
            MenuTile.SOUND -> flip(Settings.PREF_SOUND_ON, Defaults.PREF_SOUND_ON)
            MenuTile.VIBRATION -> flip(Settings.PREF_VIBRATE_ON, Defaults.PREF_VIBRATE_ON)
            MenuTile.NUMBER_ROW -> {
                prefs.edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, !Settings.getValues().mShowsNumberRow) }
                switcher.closeMenu()
                switcher.reloadKeyboard()
            }
            else -> {
                if (!tile.staysOpen) switcher.closeMenu()
                switcher.sendToolbarKey(tile.key!!)
                if (tile.staysOpen) showTiles()
            }
        }
    }

    /** Turns key sounds or vibration on or off, and lets the person hear and feel the result. */
    private fun flip(key: String, default: Boolean) {
        prefs.edit { putBoolean(key, !prefs.getBoolean(key, default)) }
        showTiles()
        AudioAndHapticFeedbackManager.getInstance().tryOut(this)
    }

    // ---- rearranging ----

    @SuppressLint("NotifyDataSetChanged")
    private fun showEditor() {
        removeAllViews()
        val shown = MenuTile.shown(prefs).toMutableList()
        val column = column()
        column.addView(header(R.string.menu_rearrange_hint) { showTiles() })

        val list = RecyclerView(context)
        lateinit var helper: ItemTouchHelper
        val adapter = object : RecyclerView.Adapter<Holder>() {
            private fun hidden() = MenuTile.available - shown.toSet()
            override fun getItemCount() = MenuTile.available.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(FrameLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, 54.dp)
            })

            @SuppressLint("ClickableViewAccessibility")
            override fun onBindViewHolder(holder: Holder, position: Int) {
                val box = holder.itemView as FrameLayout
                box.removeAllViews()
                val used = position < shown.size
                val tile = if (used) shown[position] else hidden()[position - shown.size]
                val view = tileView(tile, false)
                view.alpha = if (used) 1f else 0.45f
                ViewCompat.setStateDescription(view, context.getString(if (used) R.string.menu_on else R.string.menu_off))
                view.addView(label(if (used) "−" else "+", 20f, muted))
                view.onTap {
                    if (tile !in shown) shown += tile
                    else if (shown.size > 1) shown -= tile
                    MenuTile.save(prefs, shown)
                    notifyDataSetChanged()
                }
                if (used) view.setOnLongClickListener { helper.startDrag(holder); true }
                box.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(5.dp, 5.dp, 5.dp, 5.dp) })
            }
        }
        helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            override fun isLongPressDragEnabled() = false // the tiles take the long press, see above
            override fun onMove(recyclerView: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val start = from.bindingAdapterPosition
                val end = to.bindingAdapterPosition
                if (start !in shown.indices || end !in shown.indices) return false
                shown.add(end, shown.removeAt(start))
                adapter.notifyItemMoved(start, end)
                return true
            }
            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun clearView(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, holder)
                MenuTile.save(prefs, shown)
                recyclerView.post { adapter.notifyDataSetChanged() }
            }
        })
        list.layoutManager = GridLayoutManager(context, COLUMNS)
        list.adapter = adapter
        helper.attachToRecyclerView(list)
        column.addView(list, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(column)
    }

    // ---- last typed ----

    /** The texts typed last, to put one back or copy it. */
    private fun showLastTyped() {
        removeAllViews()
        val typed = KeyboardSwitcher.getInstance().latinIME?.lastTyped
        val on = prefs.getBoolean(Settings.PREF_KEEP_LAST_TYPED, Defaults.PREF_KEEP_LAST_TYPED)
        val texts = if (on) typed?.recent.orEmpty() else emptyList()
        val column = column()
        column.addView(header(if (texts.isEmpty()) R.string.menu_last_typed else R.string.last_typed_hint) { showTiles() })
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (text in texts) list.addView(textRow(text), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 52.dp).apply { setMargins(5.dp, 5.dp, 5.dp, 0) })
        if (texts.isEmpty()) {
            list.addView(label(context.getString(if (on) R.string.last_typed_empty else R.string.last_typed_off), 15f, muted).apply {
                gravity = Gravity.CENTER
                maxLines = 5
                setPadding(24.dp, 28.dp, 24.dp, 16.dp)
            })
            if (!on) list.addView(smallButton(R.string.last_typed_turn_on) {
                prefs.edit { putBoolean(Settings.PREF_KEEP_LAST_TYPED, true) }
                showLastTyped()
            }, buttonPlace())
        } else list.addView(smallButton(R.string.last_typed_clear) {
            typed?.clear()
            showLastTyped()
        }, buttonPlace())
        column.addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(column)
    }

    private fun textRow(text: String) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = pressable(pill(colors.get(ColorType.KEY_BACKGROUND)))
        setPadding(20.dp, 0, 4.dp, 0)
        addView(label(text.trim().take(200).replace('\n', ' '), 14f, ink), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(ImageView(context).apply {
            setImageDrawable(KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.COPY.name, context))
            setColorFilter(muted)
            setPadding(13.dp, 13.dp, 13.dp, 13.dp)
            contentDescription = context.getString(R.string.last_typed_copy)
            onTap {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
                KeyboardSwitcher.getInstance().closeMenu()
            }
        }, LinearLayout.LayoutParams(48.dp, 48.dp))
        onTap {
            KeyboardSwitcher.getInstance().closeMenu()
            KeyboardSwitcher.getInstance().latinIME?.lastTyped?.bringBack(text)
        }
    }

    private fun smallButton(@StringRes text: Int, action: () -> Unit) = label(context.getString(text), 15f, ink).apply {
        gravity = Gravity.CENTER
        background = pressable(pill(colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND)))
        setPadding(24.dp, 0, 24.dp, 0)
        onTap(action)
    }

    private fun buttonPlace() = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 44.dp).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        topMargin = 10.dp
        bottomMargin = 10.dp
    }

    // ---- translate ----

    private var stopTranslating: Runnable? = null

    /** Translates what is in the box, or what was copied if the box is empty. */
    private fun showTranslate() {
        val ime = KeyboardSwitcher.getInstance().latinIME ?: return
        val values = Settings.getValues()
        val source = if (values.mInputAttributes.mIsPasswordField) null
            else ime.inputLogic.textToTranslate() ?: Translate.source(null, null, ime.clipboardHistoryManager.copiedText())
        when {
            source == null -> translateNote(R.string.translate_empty)
            source.text.length > Translate.MAX_CHARS -> translateNote(R.string.translate_too_long)
            !prefs.getBoolean(Settings.PREF_TRANSLATE_ALLOWED, Defaults.PREF_TRANSLATE_ALLOWED) -> translateNote(R.string.translate_ask, R.string.translate_allow) {
                prefs.edit { putBoolean(Settings.PREF_TRANSLATE_ALLOWED, true) }
                showTranslate()
            }
            else -> translate(source, if (source.copied) Translate.ownLanguage() else Translate.lastLanguage(prefs))
        }
    }

    /** A page that only says something, with a button if there is something to do. */
    private fun translateNote(@StringRes text: Int, @StringRes button: Int = 0, action: () -> Unit = {}) {
        removeAllViews()
        val column = column()
        column.addView(header(R.string.translate) { showTiles() })
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        list.addView(note(context.getString(text)))
        if (button != 0) list.addView(smallButton(button, action), buttonPlace())
        column.addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(column)
    }

    private fun note(text: String) = label(text, 15f, muted).apply {
        gravity = Gravity.CENTER
        maxLines = 8
        setPadding(24.dp, 24.dp, 24.dp, 12.dp)
    }

    private fun translate(source: Translate.Source, language: String) {
        stopTranslating?.run()
        removeAllViews()
        val column = column()
        column.addView(header(if (source.copied) R.string.translate_copied else R.string.translate_typed) { showTiles() })

        val chips = LinearLayout(context).apply { setPadding(5.dp, 0, 5.dp, 0) }
        for (code in Translate.languages(context, language)) {
            val on = code == language
            chips.addView(label(Translate.nameOf(code), 14f, if (on) colors.get(ColorType.ACTION_KEY_ICON) else ink).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                isSelected = on
                background = pressable(pill(colors.get(if (on) ColorType.ACTION_KEY_BACKGROUND else ColorType.KEY_BACKGROUND)))
                setPadding(18.dp, 0, 18.dp, 0)
                onTap {
                    if (!source.copied) prefs.edit { putString(Settings.PREF_TRANSLATE_TO, code) }
                    translate(source, code)
                }
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 38.dp).apply { marginEnd = 6.dp })
        }
        column.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 38.dp).apply { topMargin = 8.dp; bottomMargin = 4.dp })

        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        list.addView(note(context.getString(R.string.translate_working)))
        column.addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(context).apply { gravity = Gravity.CENTER }
        column.addView(buttons, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(column)

        stopTranslating = Translate.service?.translate(context, source.text, Translate.nameOf(language, java.util.Locale.ENGLISH)) { answer ->
            stopTranslating = null
            list.removeAllViews()
            when (answer) {
                is Translate.Answer.Done -> {
                    list.addView(label(answer.text, 17f, ink).apply {
                        maxLines = Int.MAX_VALUE
                        setPadding(18.dp, 10.dp, 18.dp, 10.dp)
                    })
                    buttons.addView(smallButton(R.string.last_typed_copy) {
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, answer.text))
                        KeyboardSwitcher.getInstance().closeMenu()
                    }, buttonPlace().apply { marginEnd = 10.dp })
                    if (!source.copied) buttons.addView(mainButton(R.string.translate_use) {
                        KeyboardSwitcher.getInstance().closeMenu()
                        KeyboardSwitcher.getInstance().latinIME?.inputLogic?.useTranslation(source, answer.text)
                    }, buttonPlace())
                }
                is Translate.Answer.Failed -> {
                    list.addView(note(answer.message))
                    list.addView(if (answer.fix == null) smallButton(R.string.gif_retry) { translate(source, language) }
                        else smallButton(R.string.translate_set_up) {
                            KeyboardSwitcher.getInstance().closeMenu()
                            answer.fix.run()
                        }, buttonPlace())
                }
            }
        }
    }

    private fun mainButton(@StringRes text: Int, action: () -> Unit) = smallButton(text, action).apply {
        setTextColor(colors.get(ColorType.ACTION_KEY_ICON))
        background = pressable(pill(colors.get(ColorType.ACTION_KEY_BACKGROUND)))
    }

    // ---- size ----

    /** The size the finger asks for. The keys are built for it once the finger rests, until then they are stretched. */
    private var wantedScale = 0f
    private val buildKeys = Runnable { setScale(wantedScale) }

    /** The keyboard in a frame whose top edge follows the finger. The keys stay visible below. */
    @SuppressLint("ClickableViewAccessibility")
    private fun showSize() {
        isResizing = true
        removeAllViews()
        setBackgroundColor(ColorUtils.setAlphaComponent(colors.get(ColorType.MAIN_BACKGROUND), 0xA0))
        KeyboardSwitcher.getInstance().showKeysBelowMenu()

        val accent = colors.get(ColorType.ACTION_KEY_BACKGROUND)
        addView(View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = 14f.dp
                setStroke(3.dp, accent)
            }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(4.dp, 10.dp, 4.dp, 4.dp) })
        val handle = FrameLayout(context).apply {
            addView(View(context).apply { background = pill(accent) }, LayoutParams(64.dp, 14.dp, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = 4.dp })
            contentDescription = context.getString(R.string.menu_size_hint)
        }
        // for people who can't drag
        ViewCompat.addAccessibilityAction(handle, context.getString(R.string.menu_larger)) { _, _ -> setScale(scale() + STEP); true }
        ViewCompat.addAccessibilityAction(handle, context.getString(R.string.menu_smaller)) { _, _ -> setScale(scale() - STEP); true }
        addView(handle, LayoutParams(160.dp, 48.dp, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        fun button(@StringRes text: Int, fill: ColorType, content: Int, action: () -> Unit) = label(context.getString(text), 16f, content).apply {
            gravity = Gravity.CENTER
            background = pressable(pill(colors.get(fill)))
            setPadding(26.dp, 0, 26.dp, 0)
            onTap(action)
        }
        val row = LinearLayout(context)
        row.addView(button(R.string.menu_size_reset, ColorType.FUNCTIONAL_KEY_BACKGROUND, ink) { setScale(defaultScale()) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 48.dp).apply { marginEnd = 12.dp })
        row.addView(button(R.string.menu_done, ColorType.ACTION_KEY_BACKGROUND, colors.get(ColorType.ACTION_KEY_ICON)) { KeyboardSwitcher.getInstance().closeMenu() },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 48.dp))
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        var startY = 0f
        var startScale = 0f
        var perScale = 1f
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    removeCallbacks(buildKeys)
                    setScale(wantedScale.takeIf { it > 0f } ?: scale())
                    startY = event.rawY
                    startScale = scale()
                    perScale = (height - paddingBottom).coerceAtLeast(1) / startScale
                }
                MotionEvent.ACTION_MOVE -> {
                    wantedScale = allowed(startScale + (startY - event.rawY) / perScale)
                    KeyboardSwitcher.getInstance().stretchKeys(wantedScale / scale())
                    removeCallbacks(buildKeys)
                    postDelayed(buildKeys, REST_MS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(buildKeys)
                    if (wantedScale > 0f) buildKeys.run()
                }
            }
            true
        }
    }

    private fun landscape() = Settings.getValues().mDisplayOrientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private fun scale() = Settings.getValues().mKeyboardHeightScale
    private fun defaultScale() = Settings.defaultHeightScale(landscape())
    private fun allowed(scale: Float) = scale.coerceIn(0.7f * defaultScale(), 1.4f * defaultScale())

    /** Builds the keys for this size. */
    private fun setScale(value: Float) {
        val new = allowed(value)
        wantedScale = 0f
        KeyboardSwitcher.getInstance().stretchKeys(1f)
        if (new == scale()) return
        Settings.getInstance().writeHeightScale(new)
        KeyboardSwitcher.getInstance().reloadKeyboard()
        KeyboardSwitcher.getInstance().showKeysBelowMenu()
    }

    // ---- parts ----

    private fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(6.dp, 4.dp, 6.dp, 4.dp)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }

    private fun header(@StringRes text: Int, onDone: () -> Unit) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = pill(colors.get(ColorType.MAIN_BACKGROUND))
        setPadding(14.dp, 2.dp, 4.dp, 2.dp)
        addView(label(context.getString(text), 14f, ink), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(label(context.getString(R.string.menu_done), 15f, colors.get(ColorType.ACTION_KEY_ICON)).apply {
            gravity = Gravity.CENTER
            background = pressable(pill(colors.get(ColorType.ACTION_KEY_BACKGROUND)))
            setPadding(20.dp, 0, 20.dp, 0)
            onTap(onDone)
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 36.dp))
    }

    private fun label(text: String, size: Float, color: Int) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        Settings.getInstance().customTypeface?.let { typeface = it }
    }

    private fun View.onTap(action: () -> Unit) {
        isHapticFeedbackEnabled = false
        isSoundEffectsEnabled = false
        setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            action()
        }
    }

    private fun pill(color: Int) = GradientDrawable().apply {
        cornerRadius = 100f.dp
        setColor(color)
    }

    private fun outline() = pill(Color.TRANSPARENT).apply { setStroke(1.dp, ColorUtils.setAlphaComponent(ink, 0x80)) }

    private fun pressable(shape: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 0x30)), shape, pill(Color.WHITE))

    private val Int.dp get() = dpToPx(resources)
    private val Float.dp get() = this * resources.displayMetrics.density

    private companion object {
        const val COLUMNS = 2
        const val ROWS = 3
        const val TILES_PER_PAGE = COLUMNS * ROWS
        const val STEP = 0.04f
        const val REST_MS = 160L
        val SWITCHES = setOf(MenuTile.SOUND, MenuTile.VIBRATION, MenuTile.NUMBER_ROW, MenuTile.ONE_HANDED, MenuTile.FLOATING, MenuTile.AUTOCORRECT, MenuTile.INCOGNITO, MenuTile.SPLIT)
        val EASE = android.view.animation.PathInterpolator(0.2f, 0.9f, 0.2f, 1f)
    }
}
