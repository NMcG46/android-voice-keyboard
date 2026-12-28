package com.kafkasl.phonewhisper

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.animation.doOnEnd
import androidx.core.view.doOnNextLayout
import com.kafkasl.phonewhisper.Look.Icon
import com.kafkasl.phonewhisper.Parts.Companion.MATCH
import com.kafkasl.phonewhisper.Parts.Companion.WRAP
import com.kafkasl.phonewhisper.Parts.Companion.add
import com.kafkasl.phonewhisper.Parts.Kind
import helium314.keyboard.settings.SettingsActivity
import java.io.File
import kotlin.concurrent.thread

/** The app itself: a home with one tile for each part, and a page behind each tile. */
class MainActivity : AppCompatActivity() {
    /** [closing] is the friendly line each page ends with. */
    enum class Page(val title: String, val closing: String) {
        HOME("Hold to Talk", "Go ahead, say something."),
        BUBBLE("Bubble", "Always close by, never in the way."),
        VOICE("Voice", "Talk like you would to a friend."),
        WORDS("Your words", "The more it knows your people, the better it spells them."),
        MESSAGES("Messages", "You do the talking. It does the tidying."),
        RECENT("Recent dictations", "Said something good? It's right here."),
        LOOK("Theme", "Whichever you pick, it looks good on you."),
        HELP("Help", "You've got this, and help is always here."),
        BLOCKED("Blocked apps", "It stays out of the apps you pick."),
        ABOUT("About", "Thanks for being here. More good things are on the way."),
        BUG("Report a bug", "Thank you for helping make it better."),
        CREDITS("Credits", "Built on the work of generous people."),
        SPEECH("Speech", "It's all set. Only change this if you feel like tinkering."),
        SEARCH("Search", "")
    }

    /** Everything on screen: the pages, and what floats over them. */
    private lateinit var stage: FrameLayout
    private lateinit var slide: SlideBack
    private lateinit var search: SearchPill
    private var searchedFrom = Page.HOME
    private var searchChanged: () -> Unit = {}
    /** The page drawn underneath while the one on top slides away. */
    private var beneath: Drawn? = null
    /** How far down each page was, for coming back to it. */
    private val scrolls = mutableMapOf<Page, Int>()
    private val parts by lazy { Parts(this) }
    private val headStart = HeadStart(this, ::refresh)
    private var page = Page.HOME
    /** Brings what the page in view says up to date. */
    private var refreshers = mutableListOf<() -> Unit>()
    private val goBack = object : OnBackPressedCallback(false) {
        private var from = 0f
        private var swiping = false

        // Android 14 and later pass on the finger's place while the person swipes in from an edge.
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            from = backEvent.touchX
            swiping = slide.start()
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (swiping) slide.drag((backEvent.touchX - from) * if (backEvent.swipeEdge == BackEventCompat.EDGE_RIGHT) -1 else 1)
        }

        override fun handleOnBackCancelled() {
            if (swiping) slide.letGo(false, 0f)
            swiping = false
        }

        override fun handleOnBackPressed() {
            if (swiping) slide.letGo(true, 0f) else slide.back()
            swiping = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Look.apply(this)
        super.onCreate(savedInstanceState)
        Look.follow(this)
        Smooth.screen(this)
        if (!SetupActivity.isDone(this)) {
            startActivity(Intent(this, SetupActivity::class.java)
                .putExtra(Updater.EXTRA_INSTALL, intent.getBooleanExtra(Updater.EXTRA_INSTALL, false)))
            finish()
            return
        }
        stage = FrameLayout(this).apply { fitsSystemWindows = true }
        slide = SlideBack(this).apply {
            before = ::drawBefore
            wentBack = {
                beneath?.let(::nowOn)
                beneath = null
                refresh()
            }
        }
        search = SearchPill(this, ::openSearch) { searchChanged() }
        stage.addView(slide, FrameLayout.LayoutParams(MATCH, MATCH))
        stage.addView(search, search.place())
        setContentView(stage)
        paint()
        onBackPressedDispatcher.addCallback(this, goBack)
        page = savedInstanceState?.getString(STATE_PAGE)?.let { name -> Page.entries.firstOrNull { it.name == name } } ?: Page.HOME
        if (page == Page.SEARCH) page = Page.HOME
        redraw()
        val last = prefs().getInt(KEY_LAST_VERSION, 0)
        prefs().edit().putInt(KEY_LAST_VERSION, BuildConfig.VERSION_CODE).apply()
        if (last in 1 until BuildConfig.VERSION_CODE) stage.postDelayed({ if (!isDestroyed) say("Updated to version ${BuildConfig.VERSION_NAME}") }, 600L)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PAGE, page.name)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        Updater.onChange = { runOnUiThread(::refresh) }
        PhoneBackup.onChange = { runOnUiThread(::refresh) }
        Updater.onScreenShown(this)
        PhoneBackup.keepReady(this)
        Health.check(this) { refresh() }
        refresh()
        if (intent.getBooleanExtra(PhoneBackup.EXTRA_OFFER, false)) {
            intent.removeExtra(PhoneBackup.EXTRA_OFFER)
            offerBackup()
        }
    }

    override fun onPause() {
        PhoneBackup.onChange = null
        Updater.onChange = null
        Updater.visibleScreen = null
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    // --- Moving between pages, and between light and dark ---

    /** A page that has been drawn, with what keeps it up to date. */
    private class Drawn(val page: Page, val view: ScrollView, val refreshers: MutableList<() -> Unit>)

    private fun backFrom(from: Page): Page? = when (from) {
        Page.HOME -> null
        Page.BLOCKED -> Page.BUBBLE
        Page.BUG, Page.CREDITS -> Page.ABOUT
        Page.SEARCH -> searchedFrom
        else -> Page.HOME
    }

    private fun show(to: Page) {
        scrolls[page] = (slide.page as? ScrollView)?.scrollY ?: 0
        val new = draw(to)
        nowOn(new)
        slide.forward(new.view)
    }

    private fun nowOn(new: Drawn) {
        page = new.page
        refreshers = new.refreshers
        goBack.isEnabled = page != Page.HOME
        currentFocus?.takeIf { it !== search.box }?.clearFocus()
        search.visibility = if (page == Page.BUG) View.GONE else View.VISIBLE
        search.type(page == Page.SEARCH)
    }

    /** The page underneath, as it was left. */
    private fun drawBefore(): View? {
        val to = backFrom(page) ?: return null
        return draw(to).also { beneath = it; scrollTo(it.view, scrolls[to] ?: 0) }.view
    }

    private fun scrollTo(view: ScrollView, y: Int) { if (y > 0) view.doOnNextLayout { view.scrollTo(0, y) } }

    private fun redraw() {
        val at = (slide.page as? ScrollView)?.scrollY ?: 0
        val new = draw(page)
        nowOn(new)
        slide.set(new.view)
        scrollTo(new.view, at)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::stage.isInitialized && Look.follow(this)) fadeTo { paint(); redraw() }
    }

    /** Fades from how the screen looks now to how it looks after [change]. */
    private fun fadeTo(change: () -> Unit) {
        val root = window.decorView as FrameLayout
        if (root.width == 0 || !ValueAnimator.areAnimatorsEnabled()) return change()
        val before = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(before))
        change()
        val cover = ImageView(this).apply { setImageBitmap(before) }
        root.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))
        cover.animate().alpha(0f).setDuration(PAGE_MS).withLayer().withEndAction { root.removeView(cover) }.start()
    }

    private fun paint() {
        window.decorView.setBackgroundColor(Look.BACKGROUND)
        stage.setBackgroundColor(Look.BACKGROUND)
        search.paint()
        @Suppress("DEPRECATION")
        window.statusBarColor = Look.BACKGROUND
        @Suppress("DEPRECATION")
        window.navigationBarColor = Look.BACKGROUND
        val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (Look.dark) 0 else bars, bars)
    }

    private fun refresh() = refreshers.toList().forEach { it() }

    /** Text that is asked for again on each refresh. */
    private fun live(view: LinearLayout, text: () -> String): LinearLayout {
        val sub = view.findViewWithTag<TextView>(Parts.SUBTITLE)
        val set = { val now = text(); if (sub.text.toString() != now) sub.text = now; sub.visibility = if (now.isEmpty()) View.GONE else View.VISIBLE }
        set()
        refreshers += set
        return view
    }

    private fun row(icon: Icon?, title: String, text: () -> String, onClick: () -> Unit) = live(parts.row(icon, title, " ", null, onClick), text)
    private fun switch(icon: Icon, title: String, text: String, key: String, on: Boolean, then: () -> Unit = {}) =
        parts.switchRow(icon, title, text, on) { prefs().edit().putBoolean(key, it).apply(); then() }

    private fun draw(to: Page): Drawn {
        val wasOn = page
        val had = refreshers
        val own = mutableListOf<() -> Unit>()
        page = to
        refreshers = own
        val column = parts.column(16, 14)
        if (to != Page.HOME) column.add(parts.header(to.title) { slide.back() })
        when (to) {
            Page.HOME -> home(column)
            Page.BUBBLE -> bubble(column)
            Page.VOICE -> voice(column)
            Page.WORDS -> words(column)
            Page.MESSAGES -> messages(column)
            Page.RECENT -> recent(column)
            Page.LOOK -> appearance(column)
            Page.HELP -> help(column)
            Page.BLOCKED -> blocked(column)
            Page.SPEECH -> speech(column)
            Page.ABOUT -> about(column)
            Page.BUG -> bug(column)
            Page.CREDITS -> credits(column)
            Page.SEARCH -> found(column)
        }
        if (to.closing.isNotEmpty()) column.add(parts.closing(to.closing), 6)
        // The search floats over the end of the page, so nothing may end up under it.
        column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, parts.dp(if (to == Page.BUG) 14 else SearchPill.ROOM))
        page = wasOn
        refreshers = had
        return Drawn(to, ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            clipToPadding = false
            // Pages lie over each other while they slide.
            setBackgroundColor(Look.BACKGROUND)
            addView(column)
        }, own)
    }

    // --- Search ---

    private fun openSearch() {
        searchedFrom = page
        thread(name = "search") {
            try { AppSearch.gather(applicationContext) } catch (e: Exception) { Diag.log(applicationContext, "keyboard search: ${e.javaClass.simpleName}") }
            runOnUiThread { if (page == Page.SEARCH && !isDestroyed) searchChanged() }
        }
        show(Page.SEARCH)
    }

    private fun found(column: LinearLayout) {
        val results = parts.column()
        column.add(results, 14)
        fun fill() {
            results.removeAllViews()
            val asked = search.box.text.toString()
            val all = AppSearch.all
            val hits = if (asked.isBlank()) COMMON.mapNotNull { t -> all.firstOrNull { it.title == t } } else AppSearch.find(asked, all).take(MOST_FOUND)
            if (asked.isBlank()) results.add(parts.label("People often look for"))
            if (hits.isEmpty()) results.add(parts.note("Nothing by that name. Try a simpler word, like sound or keyboard."))
            else results.add(parts.card(*hits.map { e -> parts.row(e.icon, e.title, if (e.page == null) "Keyboard" else if (e.page == Page.HOME) "Hold to Talk" else e.page.title) { goTo(e) } }.toTypedArray()))
        }
        fill()
        searchChanged = ::fill
    }

    /** Opens the page a result is on and lights the row up for a moment. */
    private fun goTo(e: AppSearch.Entry) {
        val to = e.page ?: return startActivity(e.open?.invoke(this) ?: return)
        if (to == Page.HOME) {
            // Home only holds the tiles, so go where the tile goes.
            when (e.title) {
                "Recent" -> show(Page.RECENT)
                "Backup" -> { slide.back(); offerBackup() }
                "Keyboard" -> openKeyboard()
            }
            return
        }
        show(to)
        val view = slide.page as ScrollView
        val title = find(view) { it is TextView && it.text.startsWith(e.title) } ?: return
        val row = generateSequence(title as View) { it.parent as? View }.takeWhile { it !== view }.firstOrNull { it.isClickable } ?: return
        view.doOnNextLayout {
            val at = android.graphics.Rect().also { r -> row.getDrawingRect(r); view.offsetDescendantRectToMyCoords(row, r) }
            view.scrollTo(0, at.centerY() - view.height / 3)
        }
        val light = Look.box(this, Look.ACCENT, 0f).apply { alpha = 0 }
        row.foreground = light
        ValueAnimator.ofInt(0, 60, 60, 0).apply {
            startDelay = PAGE_MS
            duration = 1500
            addUpdateListener { light.alpha = it.animatedValue as Int }
            doOnEnd { row.foreground = null }
            start()
        }
    }

    private fun find(v: View, fits: (View) -> Boolean): View? {
        if (fits(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), fits)?.let { return it }
        return null
    }

    // --- Home ---

    private fun home(column: LinearLayout) {
        column.add(strip(), 4)
        column.add(UpdateBanner(this).also { banner -> refreshers += { banner.refresh() } }, 10)
        fun count(n: Int, one: String, none: String) = if (n == 0) none else "$n $one${if (n == 1) "" else "s"}"
        val tiles = listOf(
            tile(Icon.KEYBOARD, "Keyboard", ::keyboardShort) { openKeyboard() },
            tile(Icon.BUBBLE, "Bubble", { if (DictationPrefs.alwaysShow(prefs())) "Always on" else "With keyboard" }) { show(Page.BUBBLE) },
            tile(Icon.MIC, "Voice", { DictationPrefs.startSound(prefs()).label }) { show(Page.VOICE) },
            tile(Icon.BOOK, "Your words", { count(DictationPrefs.words(prefs()).size, "word", "Add names") }) { show(Page.WORDS) },
            tile(Icon.CHAT, "Messages", { ShortcutStore.defaultPreset(prefs()).languageDisplayName() }) { show(Page.MESSAGES) },
            tile(Icon.CLOCK, "Recent", { count(RecordingStore.listClips(this).size, "message", "None yet") }) { show(Page.RECENT) },
            // Until there is a key, speech on the phone is no backup but the main thing.
            if (AppPrefs.isOnPhone(prefs()) && AppPrefs.geminiApiKey(prefs()).isBlank())
                tile(Icon.KEY, "Google key", { "Recommended" }) { openSetup(SetupActivity.Step.KEY, only = true) }
            else tile(Icon.PHONE, "Backup", ::backupShort) { offerBackup() },
            tile(Icon.TEXT, "Speech", ::speechShort) { show(Page.SPEECH) },
            tile(Icon.MOON, "Theme", { when (Look.mode(this)) { Look.Mode.AUTO -> "Automatic"; else -> Look.mode(this).label } }) { show(Page.LOOK) },
            tile(Icon.HELP, "Help", { "Check and fix" }) { show(Page.HELP) },
        )
        for ((i, pair) in tiles.chunked(2).withIndex()) {
            column.add(LinearLayout(this).apply {
                pair.forEachIndexed { n, tile ->
                    addView(tile, LinearLayout.LayoutParams(0, parts.dp(64), 1f).apply { if (n > 0) marginStart = parts.dp(10) })
                }
            }, if (i == 0) 14 else 10)
        }
        column.addView(tile(Icon.INFO, "About", { "Version ${BuildConfig.VERSION_NAME}, what's new, report a bug" }) { show(Page.ABOUT) },
            LinearLayout.LayoutParams(MATCH, parts.dp(64)).apply { topMargin = parts.dp(10) })
    }

    private fun speechShort() = when {
        AppPrefs.isOnPhone(prefs()) -> "On this phone"
        AppPrefs.isElevenLabs(prefs()) -> "ElevenLabs"
        else -> "Google Gemini"
    }

    private fun keyboardShort(): String {
        return when (Checkup.keyboard(this)) {
            Checkup.Keyboard.OFF -> "Turn it on"
            Checkup.Keyboard.ON -> "On, not in use"
            Checkup.Keyboard.IN_USE -> "In use"
        }
    }

    private fun tile(icon: Icon, title: String, text: () -> String, onClick: () -> Unit) =
        live(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(parts.dp(13), 0, parts.dp(5), 0)
            parts.pressable(this, 32f, Look.CARD, onClick)
            addView(Look.tile(context, icon).apply { background = Look.box(context, Look.TINT, 19f) },
                LinearLayout.LayoutParams(parts.dp(38), parts.dp(38)).apply { marginEnd = parts.dp(10) })
            addView(parts.column().apply {
                addView(parts.text(title, 15f, Look.INK, strong = true).apply { maxLines = 1 })
                addView(parts.text(" ", 12.5f).apply { tag = Parts.SUBTITLE; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
        }, text)

    /** Whether it's working and up to date, at a glance. A tap fixes what isn't. */
    private fun strip() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(parts.dp(8), parts.dp(8), parts.dp(18), parts.dp(8))
        parts.pressable(this, 40f, Look.CARD) { fix() }
        addView(OrbView(context), LinearLayout.LayoutParams(parts.dp(72), parts.dp(72)).apply { marginEnd = parts.dp(4) })
        val title = parts.text("", 18f, Look.INK, strong = true).apply { letterSpacing = -0.01f }
        val detail = parts.text("", 13.5f)
        addView(parts.column().apply { addView(title); addView(detail) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val mark = View(context)
        addView(mark, LinearLayout.LayoutParams(parts.dp(32), parts.dp(32)).apply { marginStart = parts.dp(8) })
        var shown: Health.Now? = null
        refreshers += {
            val now = Health.now(this@MainActivity)
            if (now != shown) {
                shown = now
                title.text = now.title
                detail.text = now.detail
                detail.setTextColor(if (now.good == false) Look.WARNING else Look.MUTED)
                mark.visibility = if (now.good == null) View.INVISIBLE else View.VISIBLE
                mark.background = Look.box(context, if (now.good == false) Look.WARNING_TINT else Look.TINT, 16f)
                mark.foreground = Look.IconDrawable(if (now.good == false) Icon.ALERT else Icon.DONE, if (now.good == false) Look.WARNING else Look.ACCENT)
                contentDescription = "${now.title}. ${now.detail}"
            }
        }
        refreshers.last()()
    }

    private fun fix() = when (Health.now(this).fix) {
        Health.Fix.MICROPHONE -> openSetup(SetupActivity.Step.MICROPHONE)
        Health.Fix.BUBBLE -> openSetup(SetupActivity.Step.BUBBLE)
        Health.Fix.KEY -> if (AppPrefs.isElevenLabs(prefs())) show(Page.SPEECH) else openSetup(SetupActivity.Step.KEY)
        Health.Fix.MODEL -> { PhoneBackup.download(this); refresh() }
        Health.Fix.UPDATE -> Updater.installNow(this)
        Health.Fix.CHECK, Health.Fix.NONE -> {
            Health.check(this, again = true) { refresh() }
            Updater.check(this, asked = true)
            refresh()
        }
    }

    private fun backupShort() = when {
        PhoneBackup.downloading -> PhoneBackup.status.substringAfter(": ", "Working...")
        PhoneBackup.isReady(this) -> "Ready"
        PhoneBackup.status.isNotEmpty() -> "Try again"
        else -> "Not set up"
    }

    private fun offerBackup() {
        val onPhone = AppPrefs.isOnPhone(prefs())
        val sheet = Sheet(this, if (onPhone) "Speech on your phone" else "On-phone backup")
        if (PhoneBackup.isReady(this)) {
            sheet.text(if (onPhone) "Ready. Your phone writes your words itself, with or without internet." else "Ready. Your phone writes your words itself when Google's free limit runs out or you're offline.").button("Done")
        } else if (PhoneBackup.downloading) {
            sheet.text("${PhoneBackup.status}\n\nKeep the app open until it's done.").button("OK")
        } else {
            if (PhoneBackup.status.isNotEmpty()) sheet.view(parts.note(PhoneBackup.status))
            sheet.text((if (onPhone) "Your phone turns your voice into text by itself, with or without internet. Your voice never leaves it.\n\n" else "When Google's free limit runs out or you're offline, your phone can write your words itself. " +
                "Cleanup is a little simpler.\n\n") +
                "It's a free, one-time ${PhoneBackup.MODEL.sizeMb} MB download for English, so Wi-Fi is best.")
                .button("Not now", Kind.SOFT).button("Download") { PhoneBackup.download(this) }
        }
        sheet.show()
    }

    // --- Pages ---

    private fun bubble(column: LinearLayout) {
        column.add(parts.card(
            row(Icon.BUBBLE, "How it works", { DictationPrefs.trigger(prefs()).label }) {
                val all = DictationPrefs.Trigger.entries
                Sheet(this, "How the bubble works").choices(all.map { it.label }, DictationPrefs.trigger(prefs()).ordinal) {
                    save(DictationPrefs.KEY_TRIGGER, all[it].name)
                }.show()
            },
            switch(Icon.KEYBOARD, "Keep it on screen", "Off: it shows only while a keyboard is open",
                DictationPrefs.KEY_ALWAYS_SHOW, DictationPrefs.alwaysShow(prefs())) { WhisperAccessibilityService.instance?.refreshBubble() },
            row(Icon.UPDATE, "Reset its place", { "Back to the top right of the keyboard" }) { resetBubblePlace(); say("Back in its place") },
            row(Icon.PHONE, "Talk without a keyboard", { "Add a button to the panel you swipe down from the top. With no text box, your words are copied." }) {
                offerTile()
            },
            row(Icon.BLOCK, "Blocked apps", {
                val n = DictationPrefs.blockedApps(prefs()).size
                if (n == 0) "None. Password boxes are always skipped." else "$n blocked"
            }) { show(Page.BLOCKED) },
            row(Icon.BATTERY, "It keeps disappearing?", { "Stop your phone from putting it to sleep" }) { stayOn() },
        ), 14)
    }

    private fun voice(column: LinearLayout) {
        column.add(parts.card(
            row(Icon.SOUND, "Start sound", { "${DictationPrefs.startSound(prefs()).label}. Always soft, never on Bluetooth." }) {
                // Each choice plays as it's tapped, so the list doubles as a preview.
                val all = StartSound.entries
                Sheet(this, "Start sound").text("Tap to hear each one").choices(all.map { it.label }, DictationPrefs.startSound(prefs()).ordinal, stay = true) {
                    save(DictationPrefs.KEY_START_SOUND, all[it].name)
                    if (all[it] != StartSound.OFF) StartTone.whyQuiet(this)?.let { why -> say("Quiet, because $why") }
                    thread { StartTone.playAndWait(applicationContext) }
                }.button("Done").show()
            },
            switch(Icon.MIC, "Focus on my voice", "Turns down people talking further away",
                DictationPrefs.KEY_FOCUS_VOICE, DictationPrefs.focusVoice(prefs())),
            row(Icon.CLOCK, "Longest dictation", { "${DictationPrefs.maxSeconds(prefs())} seconds" }) {
                edit("Longest dictation", "In seconds, from 10 to 600", DictationPrefs.KEY_MAX_SECONDS, DictationPrefs.maxSeconds(prefs()).toString(), "120", reset = "120")
            },
        ), 14)
    }

    private fun words(column: LinearLayout) {
        column.add(parts.card(
            row(Icon.BOOK, "Words to recognize", {
                DictationPrefs.ownWords(prefs()).joinToString(", ") { it.canonical }.ifEmpty { "Add names and business terms" }
            }) {
                edit("Words to recognize", "One on each line, such as a name or business term. Add mishearings after an equals sign.",
                    DictationPrefs.KEY_WORDS, prefs().getString(DictationPrefs.KEY_WORDS, "").orEmpty(), "Name = misheard one, misheard two", lines = 5)
            },
            row(Icon.PEN, "Writing style", { DictationPrefs.style(prefs()).ifEmpty { "Add a short note about how you write" } }) {
                edit("Writing style", "How you write, for punctuation and capitals", DictationPrefs.KEY_STYLE,
                    DictationPrefs.style(prefs()), "Short, friendly sentences, no emoji", lines = 3)
            },
        ), 14)
        column.add(parts.label("Learned from you"), 4)
        val learned = Learner.all(prefs()).reversed()
        val rows = mutableListOf<View>(switch(Icon.LEARN, "Learn from my fixes",
            "Fix a dictated name before you send, and it's spelled right next time. The words go to Google only as spelling hints and in your encrypted backup.",
            Learner.KEY_ON, Learner.isOn(prefs())))
        for (w in learned) {
            val heard = w.heard.keys.filterNot { it.equals(w.word, true) }
            rows += parts.row(null, w.word, if (heard.isEmpty()) "" else "Heard as ${heard.joinToString(", ")}",
                parts.button("Forget", Kind.SOFT, small = true) { Learner.forget(prefs(), w.word); fadeTo(::redraw) })
        }
        column.add(parts.card(*rows.toTypedArray()))
        column.add(parts.label("A head start"), 4)
        column.add(parts.card(row(Icon.CHAT, "Learn from old chats", { headStart.status.ifEmpty { "WhatsApp, Messenger, text messages or SwiftKey" } }) { headStart.offer() }))
        column.add(parts.label("If your phone is lost or replaced"), 4)
        column.add(parts.card(
            live(parts.switchRow(Icon.PHONE, "Back up to Google", " ", Memory.isOn(prefs())) {
                prefs().edit().putBoolean(Memory.KEY_ON, it).apply()
                refresh()
            }) { Memory.status(this) },
            parts.row(Icon.HELP, "How the backup works", "What it keeps, and how to run it now") { explainMemory() },
        ))
    }

    private fun explainMemory() {
        val samsung = Build.MANUFACTURER.equals("samsung", true)
        Sheet(this, "How the backup works")
            .text("Your phone's own Google backup keeps what the app learned: words, name fixes, writing style, settings, and your saved emails, user names, phone numbers and addresses, also those typed in private browser tabs. " +
                "Your screen lock encrypts it before it leaves the phone.\n\n" +
                "Never included: anything typed in password boxes, your Google key, recordings, clipboard history and your last typed texts.\n\n" +
                "To run it now, open Settings, then ${if (samsung) "Accounts and backup, then Back up data under Google Drive" else "search for Backup"}, and tap Back up now.\n\n" +
                "On a new phone, set it up with the same Google account and restore your backup, then install Hold to Talk. Your words come back with it. Copying straight from phone to phone brings them along too, even when this is off.")
            .button("Done", Kind.SOFT)
            .button("Settings") { SetupLinks.open(this, Intent(android.provider.Settings.ACTION_SETTINGS)) }
            .show()
    }

    private fun messages(column: LinearLayout) {
        column.add(parts.card(
            switch(Icon.TEXT, "Live words in the box", "See your words in the message as you talk, then cleaned up",
                DictationPrefs.KEY_LIVE_TYPING, DictationPrefs.liveTyping(prefs())),
            row(Icon.PEN, "Language", { ShortcutStore.defaultPreset(prefs()).languageDisplayName() }) {
                val all = ShortcutStore.SUPPORTED_LANGUAGES
                Sheet(this, "Language").choices(all.map { it.second.substringBefore(" (") }, all.indexOfFirst { it.first == ShortcutStore.defaultPreset(prefs()).languageCode }) { i ->
                    savePreset { it.copy(languageCode = all[i].first, badge = if (all[i].first == "auto") "AUTO" else all[i].first.uppercase(), name = all[i].second.substringBefore(" (")) }
                }.show()
            },
            parts.switchRow(Icon.DONE, "Clean up my words", "Takes out ums and fixes punctuation and changes of mind", ShortcutStore.defaultPreset(prefs()).postProcess) { on ->
                savePreset { it.copy(postProcess = on) }
            },
            parts.switchRow(Icon.CHAT, "Use the chat for context", "Sends the messages on screen to Google to get unclear words right, with the bubble and the keyboard's mic",
                DictationPrefs.readChat(prefs()), ::setReadChat),
        ), 14)
    }

    private fun savePreset(change: (ShortcutPreset) -> ShortcutPreset) {
        ShortcutStore.save(prefs(), ShortcutStore.load(prefs()).map { if (it.isDefault) change(it) else it })
        refresh()
    }

    private fun setReadChat(on: Boolean) {
        if (!on) return prefs().edit().putBoolean(DictationPrefs.KEY_READ_CHAT, false).apply()
        Sheet(this, "Send the chat along?")
            .text("Each time you dictate, the messages on your screen go to Google with your words, including what " +
                "other people wrote. On the free plan, Google may use what it receives to improve its products, and people may review it.\n\n" +
                "It helps with names and unclear words. It works with the bubble, and with the keyboard's mic while the bubble is switched on. " +
                "It never runs in password boxes or apps you've blocked.")
            .button("Keep off", Kind.SOFT)
            .button("Turn on") { prefs().edit().putBoolean(DictationPrefs.KEY_READ_CHAT, true).apply() }
            .onClose { if (!DictationPrefs.readChat(prefs())) redraw() }
            .show()
    }

    private fun recent(column: LinearLayout) {
        RecordingStore.adoptStrays(filesDir)
        val clips = RecordingStore.listClips(this)
        if (clips.isEmpty()) return column.add(parts.note("Nothing here yet. Your last 10 dictations show up here, to copy again."), 14)
        for (clip in clips) {
            val words = clip.finalText?.takeIf { it.isNotBlank() } ?: clip.partialText.ifBlank { clip.liveDraftText }
            column.add(parts.column(16, 14).apply {
                background = Look.card(context)
                val time = android.text.format.DateUtils.getRelativeDateTimeString(context, clip.createdAtMs,
                    android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.WEEK_IN_MILLIS, 0)
                addView(parts.text("$time, ${"%d:%02d".format(clip.durationSec / 60, clip.durationSec % 60)}" + if (clip.isFailed) ". Not finished." else "",
                    12.5f, if (clip.isFailed) Look.WARNING else Look.MUTED))
                add(parts.text(words.ifBlank { "Only the sound was saved. Tap Redo to turn it into words." }, 15f, Look.INK).apply {
                    maxLines = 6
                    ellipsize = TextUtils.TruncateAt.END
                }, 4)
                add(LinearLayout(context).apply {
                    fun action(name: String, kind: Kind = Kind.SOFT, onClick: () -> Unit) = addView(parts.button(name, kind, small = true, onClick = onClick),
                        LinearLayout.LayoutParams(WRAP, parts.dp(38)).apply { marginEnd = parts.dp(8) })
                    if (words.isNotBlank()) action("Copy", if (clip.isFailed) Kind.SOFT else Kind.MAIN) { copyToClipboard(words); say("Copied") }
                    if (File(clip.wavPath).exists()) action("Redo", if (clip.isFailed) Kind.MAIN else Kind.SOFT) { retryClipFromActivity(clip) }
                    action("Delete") { RecordingStore.deleteClip(this@MainActivity, clip.id); fadeTo(::redraw) }
                }, 10)
            }, if (clip === clips.first()) 14 else 10)
        }
    }

    private fun appearance(column: LinearLayout) {
        val now = Look.mode(this)
        column.add(parts.card(*Look.Mode.entries.map { mode ->
            parts.choiceRow(mode.label, mode == now) {
                Look.setMode(this, mode)
                // Android tells the screen when the colors change. Otherwise only the mark moves.
                if (Look.follow(this)) fadeTo { paint(); redraw() } else fadeTo(::redraw)
                WhisperAccessibilityService.instance?.recolor()
            }
        }.toTypedArray()), 14)
        column.add(parts.text("The app, the bubble and the keyboard all follow this.", 13.5f).apply { setPadding(parts.dp(12), 0, parts.dp(12), 0) }, 12)
    }

    private fun help(column: LinearLayout) {
        val phone = Phone.current
        column.add(parts.text("Made for your ${phone.name} with ${phone.system}.", 14f).apply { setPadding(parts.dp(12), 0, parts.dp(12), 0) }, 10)
        column.add(parts.label("Is it working?"))
        column.add(parts.card(*Checkup.entries.map(::checkRow).toTypedArray()))
        column.add(parts.label("How do I..."))
        column.add(parts.card(
            hint(Icon.MIC, "Talk without holding", "Tap the mic once and talk. Tap it again when you're done.\n\nHolding works too: hold, talk, let go.", "Try it") { openSetup(SetupActivity.Step.TRY, only = true) },
            hint(Icon.CLOSE, "Stop and keep my words", "Tap the red cross where the bubble was. The mic stops, and what you said stays in the box.", null) {},
            hint(Icon.CLOCK, "Get a message back", "Your last 10 are under Recent, to copy again.", "Open Recent") { show(Page.RECENT) },
            hint(Icon.BOOK, "Get a name spelled right", "Fix it in the box before you send, and the app learns it. Or add it to your words.", "Open Your words") { show(Page.WORDS) },
            hint(Icon.BUBBLE, "Move the bubble", "Drag it where you want it. It stays there.", "Put it back") { resetBubblePlace(); say("Back in its place") },
            hint(Icon.PHONE, "Talk with no keyboard open", "Add a button to the panel you swipe down from the top. With no text box, your words are copied.", "Add it") { offerTile() },
            hint(Icon.SOUND, "Make key clicks instant", "Your phone plays its key click in several ways, listens, and keeps the fastest one. It takes about 35 seconds.", "Open") {
                startActivity(Intent(this, SettingsActivity::class.java).putExtra("screen", "click_speed"))
            },
            hint(Icon.SOUND, "Change key sounds and buzzing", "They're in the keyboard's own settings, along with how strong they are.", "Open") {
                startActivity(Intent(this, SettingsActivity::class.java).putExtra("screen", "sound_vibration"))
            },
            hint(Icon.KEYBOARD, "Switch keyboards", "Pick any keyboard you've turned on. By hand, it's under ${phone.keyboardPath}.", "Choose") {
                getSystemService(android.view.inputmethod.InputMethodManager::class.java).showInputMethodPicker()
            },
        ))
        column.add(parts.label("Still stuck?"))
        column.add(parts.card(
            row(Icon.HELP, "Test everything", { "Tries the mic and speech for real, and makes a report" }) { runSelfCheck() },
            row(Icon.GUIDE, "Setup guide", { "Each step again, with buttons to the right screens" }) { openSetup(SetupActivity.Step.WELCOME) },
            row(Icon.PLAY, "Practice", { "Try it in a test box" }) { openSetup(SetupActivity.Step.TRY, only = true) },
            row(Icon.BUG, "Report a bug", { "Say what went wrong and send it" }) { show(Page.BUG) },
        ))
    }

    /** One thing that has to be right, with a mark that is read again each time the page is shown. */
    private fun checkRow(what: Checkup): View {
        val mark = View(this)
        val row = parts.row(what.icon, what.title, " ", FrameLayout(this).apply { addView(mark, parts.dp(28), parts.dp(28)) }) { solve(what) }
        val words = row.findViewWithTag<TextView>(Parts.SUBTITLE)
        val read = {
            val now = what.look(this)
            words.text = now.words
            words.setTextColor(if (now.good == false) Look.WARNING else Look.MUTED)
            mark.background = Look.box(this, when (now.good) { true -> Look.TINT; false -> Look.WARNING_TINT; null -> 0 }, 14f)
            mark.foreground = when (now.good) {
                true -> Look.IconDrawable(Icon.DONE, Look.ACCENT)
                false -> Look.IconDrawable(Icon.ALERT, Look.WARNING)
                null -> null
            }
        }
        read()
        refreshers += read
        return row
    }

    private fun hint(icon: Icon, title: String, words: String, action: String?, onClick: () -> Unit) = parts.row(icon, title, "") {
        val sheet = Sheet(this, title).text(words)
        if (action == null) sheet.button("OK") else sheet.button("OK", Kind.SOFT).button(action, onClick = onClick)
        sheet.show()
    }

    private fun offerTile() {
        if (!TalkTile.offer(this)) Sheet(this, "Add the Hold to Talk button")
            .text("Swipe down twice from the top of your screen, tap the pencil, and drag Hold to Talk into the panel.").button("OK").show()
    }

    private fun about(column: LinearLayout) {
        column.add(parts.card(
            row(Icon.UPDATE, "Version ${BuildConfig.VERSION_NAME}", {
                if (!packageManager.canRequestPackageInstalls()) "Tap to allow this app to update itself" else Updater.state.text
            }) { Updater.installNow(this) },
            row(Icon.PHONE, "Storage", { storage }) { SetupLinks.open(this, SetupLinks.appInfo(this)) },
            row(Icon.BUG, "Report a bug", { "Say what went wrong and send it" }) { show(Page.BUG) },
            row(Icon.CODE, "GitHub", { "The app's code and all of its details" }) { SetupLinks.open(this, About.view(About.REPOSITORY)) },
            row(Icon.LEARN, "Built with ${About.CLAUDE}", { "Anthropic's AI wrote the code, guided by the app's owner" }) { SetupLinks.open(this, About.view("https://claude.com")) },
            row(Icon.BOOK, "Credits", { "The open-source work this app is built on" }) { show(Page.CREDITS) },
        ), 14)
        val app = applicationContext
        val sizes = mutableListOf<() -> Unit>()
        thread(name = "sizes") {
            val used = Sizes.note(app) ?: return@thread
            runOnUiThread {
                storage = "The app takes up ${Sizes.mb(used.app)}. Your settings, recordings and downloads add ${Sizes.mb(used.yours)}."
                if (!isDestroyed) { refresh(); sizes.forEach { it() } }
            }
        }
        column.add(parts.label("What's new"), 4)
        for ((i, note) in About.notes(this).withIndex()) {
            column.add(parts.column(16, 14).apply {
                background = Look.card(context)
                addView(parts.text("Version ${note.version}", 15f, Look.INK, strong = true))
                val size = parts.text("", 12.5f, Look.ACCENT, strong = true)
                val fill = {
                    size.text = Sizes.words(app, note.version.substringAfter('.').toIntOrNull() ?: 0, note.size)
                    size.visibility = if (size.text.isEmpty()) View.GONE else View.VISIBLE
                }
                fill()
                sizes += fill
                add(size, 2)
                for (line in note.lines) add(LinearLayout(context).apply {
                    addView(parts.text("\u2022", 14f), LinearLayout.LayoutParams(parts.dp(14), WRAP))
                    addView(parts.text(line, 14f), LinearLayout.LayoutParams(0, WRAP, 1f))
                }, 5)
            }, if (i == 0) 0 else 10)
        }
    }

    private var storage = "Adding it up..."

    private fun bug(column: LinearLayout) {
        val said = parts.field(bugText, "What went wrong, and what did you expect?", 4).apply {
            background = Look.box(context, Look.CARD, 20f, Look.LINE)
            inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable) { bugText = s.toString() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val details = Diag.publicReport(this)
        column.add(said, 14)
        column.add(parts.note("Reports on GitHub are public, and you need a free GitHub account. You check it and press Submit there yourself."), 12)
        fun send(go: () -> Unit) = if (bugText.isBlank()) { say("Write a few words first"); said.requestFocus(); Unit } else go()
        column.add(parts.button("Open on GitHub") { send { SetupLinks.open(this, About.view(About.issue(bugText, details))) } }, 12)
        column.add(LinearLayout(this).apply {
            addView(parts.button("Share", Kind.SOFT) {
                send {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "$bugText\n\n$details"), null))
                }
            }, LinearLayout.LayoutParams(0, parts.dp(52), 1f))
            addView(parts.button("Copy", Kind.SOFT) { send { copyToClipboard("$bugText\n\n$details"); say("Copied") } },
                LinearLayout.LayoutParams(0, parts.dp(52), 1f).apply { marginStart = parts.dp(10) })
        }, 10)
        column.add(parts.label("This goes along with it"), 4)
        column.add(parts.text(details, 12f).apply {
            setPadding(parts.dp(16), parts.dp(14), parts.dp(16), parts.dp(14))
            background = Look.card(context)
            setTextIsSelectable(true)
        })
        column.add(parts.text("It never holds what you dictated, your key, your word list, or which apps you use.", 13f).apply {
            setPadding(parts.dp(12), 0, parts.dp(12), 0)
        }, 10)
    }

    private var bugText = ""

    private fun credits(column: LinearLayout) {
        column.add(parts.card(*About.CREDITS.map { c ->
            row(null, c.name, { c.about }) { SetupLinks.open(this, About.view(c.link)) }
        }.toTypedArray()), 14)
        column.add(parts.label("Licenses"), 4)
        column.add(parts.card(*About.licenses(this).map { (name, file) ->
            row(null, name, { "" }) { Sheet(this, name).text(About.read(this, file)).button("Close", Kind.SOFT).show() }
        }.toTypedArray()))
    }

    private fun runSelfCheck() {
        var waiting = true
        val sheet = Sheet(this, "Checking...").text("Say something out loud. This takes a few seconds.").onClose { waiting = false }.show()
        SelfCheck.run(applicationContext) { lines ->
            runOnUiThread {
                if (isFinishing || isDestroyed || !waiting) return@runOnUiThread
                sheet.close()
                val results = parts.column()
                for (l in lines) results.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, parts.dp(8), 0, parts.dp(8))
                    addView(Look.tile(context, if (l.ok) Icon.DONE else Icon.ALERT, if (l.ok) Look.ACCENT else Look.WARNING, if (l.ok) Look.TINT else Look.WARNING_TINT),
                        LinearLayout.LayoutParams(parts.dp(32), parts.dp(32)).apply { marginEnd = parts.dp(12) })
                    addView(parts.text(l.text, 15f, Look.INK), LinearLayout.LayoutParams(0, WRAP, 1f))
                })
                Sheet(this, if (lines.all { it.ok }) "Everything checks out" else "Found a problem").view(results)
                    .text("The report has these results, recent errors and the app you were in. It never includes your key or your words.")
                    .button("Close", Kind.SOFT)
                    .button("Copy report") { Diag.copyReport(this, lines); say("Copied. Paste it to Claude.") }
                    .show()
            }
        }
    }

    private fun blocked(column: LinearLayout) {
        column.add(parts.text("The bubble never shows in the apps you turn on here.", 14f).apply { setPadding(parts.dp(12), 0, parts.dp(12), 0) }, 12)
        val list = parts.column()
        column.add(list, 12)
        thread {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val off = DictationPrefs.blockedApps(prefs())
            val apps = packageManager.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
                .distinctBy { it.first }.sortedWith(compareBy({ it.first !in off }, { it.second.lowercase() }))
            runOnUiThread {
                if (isDestroyed || page != Page.BLOCKED) return@runOnUiThread
                for ((id, name) in apps) list.addView(parts.switchRow(null, name, "", id in off) { on ->
                    val all = DictationPrefs.blockedApps(prefs()).toMutableSet()
                    if (on) all += id else all -= id
                    prefs().edit().putStringSet(DictationPrefs.KEY_BLOCKED_APPS, all).apply()
                })
                Look.asCard(list)
                if (ValueAnimator.areAnimatorsEnabled()) { list.alpha = 0f; list.animate().alpha(1f).setDuration(Look.QUICK_MS).start() }
            }
        }
    }

    private fun speech(column: LinearLayout) {
        val local = AppPrefs.isOnPhone(prefs())
        val eleven = AppPrefs.isElevenLabs(prefs())
        column.add(parts.text("What turns your voice into words. It works as it is, so you can leave this alone.", 14f).apply { setPadding(parts.dp(12), 0, parts.dp(12), 0) }, 10)
        column.add(parts.label("Speech to text"))
        val speech = mutableListOf<View>(parts.switchRow(Icon.MIC, "Use an online service", if (local) "Off. Your phone writes your words, and your voice stays on it." else "On. Turn it off to keep your voice on this phone.", !local) { on ->
            // There is nothing to switch to without a key, so that comes first.
            if (on && AppPrefs.activeSttApiKey(prefs()).isBlank()) { openSetup(SetupActivity.Step.KEY, only = true); redraw(); return@switchRow }
            prefs().edit().putBoolean(AppPrefs.KEY_USE_LOCAL, !on).apply()
            if (!on) WhisperAccessibilityService.instance?.reloadModel()
            fadeTo(::redraw)
        })
        if (local) {
            pickInstalledModel()
            if (AppPrefs.geminiApiKey(prefs()).isBlank()) speech.add(0, row(Icon.KEY, "Google key", { "Recommended and free. Gets more words right, tidies better, and knows more languages. Tap for the steps." }) {
                openSetup(SetupActivity.Step.KEY, only = true)
            })
            for (m in MODEL_CATALOG) speech += modelRow(m)
        } else {
            speech += row(Icon.MORE, "Service", { if (AppPrefs.isElevenLabs(prefs())) "ElevenLabs" else "Google Gemini" }) {
                Sheet(this, "Speech service").choices(listOf("Google Gemini", "ElevenLabs"), if (eleven) 1 else 0) {
                    prefs().edit().putString(AppPrefs.KEY_STT_PROVIDER, if (it == 1) AppPrefs.PROVIDER_ELEVENLABS else AppPrefs.PROVIDER_GEMINI).apply()
                    fadeTo(::redraw)
                }.show()
            }
            val keyPref = if (eleven) AppPrefs.KEY_ELEVENLABS_API_KEY else AppPrefs.KEY_GEMINI_API_KEY
            var credits = ""
            speech += row(Icon.KEY, if (eleven) "ElevenLabs key" else "Google key", { AppPrefs.maskApiKey(AppPrefs.activeSttApiKey(prefs())) + credits }) {
                edit(if (eleven) "ElevenLabs key" else "Google key", "", keyPref, AppPrefs.activeSttApiKey(prefs()), if (eleven) "sk_..." else "AIza...")
            }
            if (eleven && AppPrefs.activeSttApiKey(prefs()).isNotBlank()) {
                ElevenLabsLiveClient.fetchSubscription(AppPrefs.activeSttApiKey(prefs())) { info ->
                    if (info != null) runOnUiThread { credits = ", ${"%,d".format(info.remaining)} credits left"; refresh() }
                }
            }
            speech += row(Icon.TEXT, "Live model", { if (eleven) AppPrefs.elevenLabsStreamModel(prefs()) else AppPrefs.streamingModel(prefs()) }) {
                val usual = if (eleven) AppPrefs.DEFAULT_ELEVENLABS_STREAM_MODEL else AppPrefs.DEFAULT_STREAMING_MODEL
                edit("Live model", "", if (eleven) AppPrefs.KEY_ELEVENLABS_STREAM_MODEL else AppPrefs.KEY_STREAMING_MODEL,
                    if (eleven) AppPrefs.elevenLabsStreamModel(prefs()) else AppPrefs.streamingModel(prefs()), usual, reset = usual)
            }
            speech += row(Icon.TEXT, "Recording model", { if (eleven) AppPrefs.elevenLabsRetryModel(prefs()) else AppPrefs.retryModel(prefs()) }) {
                val usual = if (eleven) AppPrefs.DEFAULT_ELEVENLABS_RETRY_MODEL else AppPrefs.DEFAULT_RETRY_MODEL
                edit("Recording model", "Used when the live connection drops", if (eleven) AppPrefs.KEY_ELEVENLABS_RETRY_MODEL else AppPrefs.KEY_RETRY_MODEL,
                    if (eleven) AppPrefs.elevenLabsRetryModel(prefs()) else AppPrefs.retryModel(prefs()), usual, reset = usual)
            }
        }
        column.add(parts.card(*speech.toTypedArray()))
        // These only say how Google tidies up, so they wait for a key.
        if (AppPrefs.effectiveCleanupApiKey(prefs()).isBlank()) return
        column.add(parts.label("Cleanup"))
        column.add(parts.card(
            row(Icon.PEN, "Model", { AppPrefs.cleanupModel(prefs()) }) {
                edit("Cleanup model", "", AppPrefs.KEY_CLEANUP_MODEL, AppPrefs.cleanupModel(prefs()), AppPrefs.DEFAULT_CLEANUP_MODEL, reset = AppPrefs.DEFAULT_CLEANUP_MODEL)
            },
            row(Icon.GUIDE, "Address", { AppPrefs.cleanupBaseUrl(prefs()) }) {
                edit("Cleanup address", "Any OpenAI-compatible service", AppPrefs.KEY_CLEANUP_BASE_URL, AppPrefs.cleanupBaseUrl(prefs()),
                    AppPrefs.DEFAULT_CLEANUP_BASE_URL, reset = AppPrefs.DEFAULT_CLEANUP_BASE_URL)
            },
            row(Icon.KEY, "Separate key", {
                prefs().getString(AppPrefs.KEY_CLEANUP_API_KEY, "").orEmpty().trim().let { if (it.isEmpty()) "Not needed. It uses your Google key." else AppPrefs.maskApiKey(it) }
            }) {
                edit("Separate cleanup key", "", AppPrefs.KEY_CLEANUP_API_KEY, prefs().getString(AppPrefs.KEY_CLEANUP_API_KEY, "").orEmpty(), "Leave empty to use your Google key")
            },
            row(Icon.BOOK, "Instructions", { "What Google is told to do with your words" }) {
                edit("Cleanup instructions", "", AppPrefs.KEY_CLEANUP_PROMPT, AppPrefs.cleanupPrompt(prefs()), "Instructions", lines = 6, reset = PostProcessor.DEFAULT_PROMPT)
            },
        ))
    }

    private fun pickInstalledModel() {
        val now = prefs().getString(AppPrefs.KEY_LOCAL_MODEL, "").orEmpty()
        if (now.isBlank() || !File(filesDir, "models/$now").exists()) {
            MODEL_CATALOG.firstOrNull { ModelDownloader.isInstalled(this, it) }?.let { selectModel(it.archive) }
        }
    }

    private fun modelRow(model: Model): View {
        val about = "${model.quality}, ${model.sizeMb} MB"
        if (ModelDownloader.isInstalled(this, model)) {
            return parts.choiceRow(model.name, prefs().getString(AppPrefs.KEY_LOCAL_MODEL, "") == model.archive) { selectModel(model.archive); fadeTo(::redraw) }
        }
        lateinit var row: LinearLayout
        val get = parts.button("Get", Kind.SOFT, small = true) {
            if (downloads[model.archive].let { it != null && !it.startsWith("Stopped") }) return@button
            downloads[model.archive] = "Starting..."
            refresh()
            ModelDownloader.download(this, model) { state ->
                runOnUiThread {
                    when (state) {
                        is DownloadState.Downloading -> downloads[model.archive] = "Downloading: ${(state.progress * 100).toInt()}%"
                        is DownloadState.Extracting -> downloads[model.archive] = "Unpacking..."
                        is DownloadState.Done -> { downloads -= model.archive; selectModel(model.archive); if (page == Page.SPEECH) redraw() }
                        is DownloadState.Error -> downloads[model.archive] = "Stopped. Check your internet and free space."
                    }
                    refresh()
                }
            }
        }
        row = parts.row(null, model.name, about, get)
        return live(row) { downloads[model.archive] ?: about }
    }

    private val downloads = mutableMapOf<String, String>()

    private fun selectModel(archive: String) {
        prefs().edit().putString(AppPrefs.KEY_LOCAL_MODEL, archive).apply()
        WhisperAccessibilityService.instance?.reloadModel()
    }

    private fun retryClipFromActivity(clip: SavedClip) {
        val useElevenLabs = AppPrefs.isElevenLabs(prefs())
        val apiKey = AppPrefs.activeSttApiKey(prefs())
        val onPhone = AppPrefs.isOnPhone(prefs())
        if (onPhone && !PhoneBackup.isReady(this)) {
            say("The speech download isn't done yet")
            return
        }
        val wavFile = File(clip.wavPath)
        if (!wavFile.exists()) {
            say("That recording is gone")
            return
        }
        say("Working on it...")
        val preset = ShortcutStore.findById(prefs(), clip.presetId)

        thread {
            val bytes = try { wavFile.readBytes() } catch (e: Exception) {
                runOnUiThread { say("That recording can't be read") }
                return@thread
            }
            val cb: (RestResult) -> Unit = { res ->
                val raw = res.text?.trim().orEmpty()
                if (raw.isEmpty()) {
                    runOnUiThread { say("That didn't work. ${Problem.explain(res.error.orEmpty()).text}") }
                } else {
                    val cleanupKey = AppPrefs.effectiveCleanupApiKey(prefs())
                    if (preset.postProcess && cleanupKey.isNotBlank() && !onPhone) {
                        PostProcessor.process(
                            rawText = raw,
                            prompt = Cleanup.prompt(AppPrefs.cleanupPrompt(prefs()),
                                DictationPrefs.words(prefs()), DictationPrefs.style(prefs())),
                            apiKey = cleanupKey,
                            baseUrl = AppPrefs.cleanupBaseUrl(prefs()),
                            model = AppPrefs.cleanupModel(prefs()),
                            context = null,
                            languageCode = clip.languageCode
                        ) { pp ->
                            val finalOut = pp.text?.takeIf { it.isNotBlank() }?.let { Cleanup.lively(it, DictationPrefs.style(prefs())) } ?: raw
                            RecordingStore.upsertClip(
                                this,
                                clip.copy(finalText = finalOut, status = RecordingStore.STATUS_COMPLETED)
                            )
                            runOnUiThread {
                                copyToClipboard(finalOut)
                                say("Done, and copied")
                                redraw()
                            }
                        }
                    } else {
                        val finished = if (preset.postProcess) Cleanup.offline(raw, DictationPrefs.words(prefs()), punctuate = onPhone, style = DictationPrefs.style(prefs())) else raw
                        RecordingStore.upsertClip(
                            this,
                            clip.copy(finalText = finished, status = RecordingStore.STATUS_COMPLETED)
                        )
                        runOnUiThread {
                            copyToClipboard(finished)
                            say("Done, and copied")
                            redraw()
                        }
                    }
                }
            }
            if (onPhone) {
                val text = try { PhoneBackup.transcribe(this, DictationSession.floats(bytes.copyOfRange(minOf(44, bytes.size), bytes.size))) } catch (_: Exception) { null }
                cb(RestResult(text, if (text == null) "Something went wrong on the phone" else "no speech heard"))
            } else if (useElevenLabs) {
                ElevenLabsLiveClient.transcribeWav(bytes, apiKey, AppPrefs.elevenLabsRetryModel(prefs()), clip.languageCode, cb)
            } else {
                GeminiLiveClient.transcribeWav(bytes, apiKey, AppPrefs.retryModel(prefs()), clip.languageCode, cb)
            }
        }
    }

    // --- Small things ---

    private fun save(key: String, value: String) {
        prefs().edit().putString(key, value).apply()
        refresh()
    }

    /** A sheet with one box to type in. [reset] adds a button that puts the usual value back. */
    private fun edit(title: String, about: String, key: String, value: String, hint: String, lines: Int = 1, reset: String? = null) {
        val field = parts.field(value, hint, lines)
        val sheet = Sheet(this, title)
        if (about.isNotEmpty()) sheet.text(about)
        sheet.view(field, 12)
        if (reset != null) sheet.button("Reset", Kind.SOFT) { save(key, reset) } else sheet.button("Cancel", Kind.SOFT)
        sheet.button("Save") {
            save(key, field.text.toString().trim().ifEmpty { reset.orEmpty() })
            if (key == AppPrefs.KEY_GEMINI_API_KEY) Health.check(this, again = true) { refresh() }
        }.show()
    }

    /** Back to the top right of the keyboard. */
    private fun resetBubblePlace() {
        WhisperAccessibilityService.instance?.resetSpot() ?: prefs().edit().remove(AppPrefs.KEY_OVERLAY_EDGE_LEFT)
            .remove(AppPrefs.KEY_OVERLAY_Y).remove(AppPrefs.KEY_OVERLAY_KEYBOARD_OFFSET).apply()
    }

    private fun openSetup(step: SetupActivity.Step, only: Boolean = false) =
        startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_STEP, step.name).putExtra(SetupActivity.EXTRA_ONLY, only))

    /** Its settings once it's in use, and until then the steps to get there. */
    private fun openKeyboard() {
        if (Checkup.keyboard(this) == Checkup.Keyboard.IN_USE) startActivity(Intent(this, SettingsActivity::class.java))
        else openSetup(SetupActivity.Step.KEYBOARD, only = true)
    }

    private fun stayOn() {
        val phone = Phone.current
        if (Checkup.BATTERY.look(this).good == true) {
            Sheet(this, "It stays on").text("Your phone lets it keep running. If the bubble still goes away, restart your phone, then see if it's on under Help.").button("OK").show()
            return
        }
        Sheet(this, "Keep it running").text("Your ${phone.name} can put apps to sleep to save battery. Tap the button, then tap Allow.\n\n" +
            "If nothing pops up, open the app's info page instead and tap ${phone.batteryPath}.")
            .button("App info", Kind.SOFT) { SetupLinks.open(this, SetupLinks.appInfo(this)) }
            .button("Keep it on") { SetupLinks.open(this, *SetupLinks.stayOn(this)) }.show()
    }

    private fun solve(what: Checkup) {
        when (what) {
            Checkup.MICROPHONE -> openSetup(SetupActivity.Step.MICROPHONE, only = true)
            Checkup.BUBBLE -> openSetup(SetupActivity.Step.BUBBLE, only = true)
            Checkup.SPEECH -> if (AppPrefs.isOnPhone(prefs()) && !PhoneBackup.isReady(this)) offerBackup() else if (AppPrefs.isOnPhone(prefs()) || AppPrefs.isElevenLabs(prefs())) show(Page.SPEECH)
                else openSetup(SetupActivity.Step.KEY, only = true)
            Checkup.KEYBOARD -> openKeyboard()
            Checkup.BATTERY -> stayOn()
            Checkup.UPDATES -> openSetup(SetupActivity.Step.UPDATES, only = true)
            Checkup.SOUND -> Sheet(this, "Start sound").text("${Checkup.SOUND.look(this).words}.\n\n" +
                "It's always soft, even at full volume. It never plays on silent or vibrate, or over headphones or Bluetooth. Pick another sound, or none, under Voice.")
                .button("Voice", Kind.SOFT) { show(Page.VOICE) }
                .button("Volume") { SetupLinks.open(this, *SetupLinks.volume()) }.show()
            Checkup.BACKUP -> offerBackup()
        }
    }

    private var saying: View? = null

    /** A few words at the bottom that leave by themselves, in the app's own look. */
    private fun say(words: String) {
        saying?.let(stage::removeView)
        val pill = parts.text(words, 14f, Look.BACKGROUND, strong = true).apply {
            setPadding(parts.dp(20), parts.dp(12), parts.dp(20), parts.dp(12))
            background = Look.box(context, Look.INK, 24f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        saying = pill
        val margin = parts.dp(24)
        stage.addView(pill, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(margin, 0, margin, margin + parts.dp(if (search.visibility == View.VISIBLE) SearchPill.ROOM - 12 else 0)) })
        pill.alpha = 0f
        pill.translationY = margin.toFloat()
        pill.animate().alpha(1f).translationY(0f).setDuration(Look.QUICK_MS).setInterpolator(Look.EASE).start()
        pill.postDelayed({
            pill.animate().alpha(0f).translationY(margin.toFloat()).setDuration(Look.QUICK_MS).withEndAction { stage.removeView(pill) }.start()
        }, 2600L)
    }

    private fun copyToClipboard(text: String) =
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Hold to Talk", text))

    private fun prefs() = getSharedPreferences(AppPrefs.PREFS_NAME, MODE_PRIVATE)

    companion object {
        const val KEY_LAST_VERSION = "last_version_seen"
        private const val STATE_PAGE = "page"
        private const val PAGE_MS = 320L
        private const val MOST_FOUND = 12
        private val COMMON = listOf("Start sound", "Words to recognize", "Keyboard", "Language", "Dark", "Storage")
    }
}
