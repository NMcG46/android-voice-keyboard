package com.kafkasl.phonewhisper

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AppOpsManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Links into the exact settings screens and web pages that setup sends people to. */
object SetupLinks {
    const val GEMINI_KEYS = "https://aistudio.google.com/api-keys"

    /** Opens the first of [intents] that this phone allows. */
    fun open(activity: Activity, vararg intents: Intent) {
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: Exception) {
                // Missing on this phone, or reserved for system apps. Try the next one.
            }
        }
        try { activity.startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: android.content.ActivityNotFoundException) {
            // A phone without a settings app has nowhere to go. The steps stay on screen.
        }
    }

    /** Closest first: this app's own switch, Samsung's list of installed apps, then the general screen. */
    fun accessibility(ctx: Context): Array<Intent> {
        val service = ComponentName(ctx, WhisperAccessibilityService::class.java).flattenToString()
        return arrayOf(
            Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME, service),
            Intent("com.samsung.accessibility.installed_service"),
            // Settings highlights this app's row when it understands these extras, and ignores them otherwise.
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(":settings:fragment_args_key", service)
                .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", service) })
        )
    }

    fun appInfo(ctx: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    fun keyboards() = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)

    /** Asks right away on most phones, and opens the app's own page on the others. */
    fun stayOn(ctx: Context) = arrayOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")), appInfo(ctx))

    fun volume() = arrayOf(Intent(Settings.Panel.ACTION_VOLUME), Intent(Settings.ACTION_SOUND_SETTINGS))

    fun allowUpdates(ctx: Context) =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
}

/**
 * Android 13 and later block accessibility for apps installed from outside a store until the person
 * allows it on the app's info page. That option appears there only after Android has blocked the app once.
 */
object RestrictedSettings {
    enum class Stage { TURN_ON, GET_BLOCKED_FIRST, ALLOW }

    /** True or false when Android tells us, null when it doesn't. */
    fun isBlocked(ctx: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            val ops = ctx.getSystemService(AppOpsManager::class.java)
            ops.unsafeCheckOpRawNoThrow("android:access_restricted_settings", Process.myUid(), ctx.packageName) !=
                AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            null
        }
    }

    /**
     * [triedSwitch]: the person has been to the accessibility screen and come back with the switch still off.
     * [triedAllow]: they have also been to the app info page since.
     */
    fun stage(blocked: Boolean?, triedSwitch: Boolean, triedAllow: Boolean): Stage = when {
        blocked == false -> Stage.TURN_ON
        blocked == true -> if (triedSwitch) Stage.ALLOW else Stage.GET_BLOCKED_FIRST
        triedSwitch && !triedAllow -> Stage.ALLOW
        else -> Stage.TURN_ON
    }
}

/** Walks a new user through setup, one task per screen. Each task has a button that opens the right place. */
class SetupActivity : AppCompatActivity() {

    /** [KEY] comes after the end because setup never asks for it. It is a page of its own, opened from the settings. */
    enum class Step { WELCOME, MICROPHONE, BUBBLE, UPDATES, KEYBOARD, TRY, KEY }

    companion object {
        const val KEY_DONE = "setup_done"
        const val EXTRA_STEP = "step"
        /** Shows just this one step and then goes back to where the person came from. */
        const val EXTRA_ONLY = "only"
        private const val STEP_ROW = "step_row"
        private const val STATE_STEP = "step"
        private const val STATE_TRIED_SWITCH = "tried_switch"
        private const val STATE_TRIED_ALLOW = "tried_allow"

        fun isDone(ctx: Context) =
            ctx.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false)
    }

    private var step = Step.WELCOME
    private var shownStep: Step? = null
    private var keyMessage = ""
    private var checkingKey = false
    private var askedForMic = false
    /** Turns true once the person has left for a settings screen, so coming back can move setup along. */
    private var waitingForReturn = false
    private var triedSwitch = false
    private val phone get() = Phone.current
    private val only get() = intent.getBooleanExtra(EXTRA_ONLY, false) || step == Step.KEY
    private var shownKeyboard: Checkup.Keyboard? = null
    private val keyboardWatch = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (step == Step.KEYBOARD && Checkup.keyboard(this@SetupActivity) != shownKeyboard) render()
        }
    }
    private var triedAllow = false
    private var pasteOnFocus = false
    private var banner: UpdateBanner? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        Look.apply(this)
        super.onCreate(savedInstanceState)
        Look.follow(this)
        Smooth.screen(this)
        val requested = savedInstanceState?.getString(STATE_STEP) ?: intent.getStringExtra(EXTRA_STEP)
        step = requested?.let { name -> Step.entries.firstOrNull { it.name == name } } ?: Step.WELCOME
        triedSwitch = savedInstanceState?.getBoolean(STATE_TRIED_SWITCH) ?: false
        triedAllow = savedInstanceState?.getBoolean(STATE_TRIED_ALLOW) ?: false
        onBackPressedDispatcher.addCallback(this, goBack)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Runs behind the other steps, so nobody waits for it.
        PhoneBackup.keepReady(this)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_STEP, step.name)
        outState.putBoolean(STATE_TRIED_SWITCH, triedSwitch)
        outState.putBoolean(STATE_TRIED_ALLOW, triedAllow)
    }

    override fun onResume() {
        super.onResume()
        // Setup can take a while, so an update that fixes something here should be reachable from here.
        Updater.onChange = { runOnUiThread { banner?.refresh() } }
        Updater.onScreenShown(this)
        PhoneBackup.onChange = { runOnUiThread { showDownload() } }
        PhoneBackup.keepReady(this)
        showDownload()
        contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, keyboardWatch)
        Return.stop()
        if (waitingForReturn) {
            waitingForReturn = false
            if (step == Step.KEY) pasteOnFocus = true
            // The phone allows it now, so straight on to the switch.
            if (step == Step.BUBBLE && triedAllow && !isComplete(step) && RestrictedSettings.isBlocked(this) == false) return openSwitch()
            // Just switched on, so the next thing is to pick it.
            if (step == Step.KEYBOARD && Checkup.keyboard(this) == Checkup.Keyboard.ON) window.decorView.postDelayed(::pickKeyboard, 400)
            if (step != Step.KEY && isComplete(step)) next() else render()
        }
    }

    /** Android only lets the app in front read what was copied, and only once its window has focus. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !pasteOnFocus) return
        pasteOnFocus = false
        if (step == Step.KEY && !checkingKey && !isComplete(step) && GeminiKey.looksCopied(copied())) pasteKey()
    }

    override fun onPause() {
        contentResolver.unregisterContentObserver(keyboardWatch)
        Updater.onChange = null
        PhoneBackup.onChange = null
        Updater.visibleScreen = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (micAllowed()) next() else render()
    }

    /** The step before. On the first one, or with only one to show, Android's own way back leaves the screen. */
    private val goBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = go(Step.entries[step.ordinal - 1])
    }

    private fun isComplete(s: Step): Boolean = when (s) {
        Step.MICROPHONE -> micAllowed()
        Step.BUBBLE -> WhisperAccessibilityService.instance != null
        Step.KEY -> AppPrefs.geminiApiKey(prefs()).isNotBlank()
        Step.UPDATES -> packageManager.canRequestPackageInstalls()
        Step.KEYBOARD -> Checkup.keyboard(this) == Checkup.Keyboard.IN_USE
        else -> true
    }

    private fun next() {
        if (only) finish() else if (step == Step.TRY) finishSetup()
        // Whatever is already in order needs no screen of its own.
        else go(Step.entries.drop(step.ordinal + 1).first { it == Step.TRY || !isComplete(it) })
    }

    private fun go(to: Step) {
        currentFocus?.let {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(it.windowToken, 0)
        }
        step = to
        render()
    }

    private fun finishSetup() {
        prefs().edit().putBoolean(KEY_DONE, true).apply()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun leaveFor(vararg intents: Intent) {
        waitingForReturn = true
        SetupLinks.open(this, *intents)
        Return.watch(this, step)
    }

    /**
     * Brings setup back by itself once the person has flipped the switch they were sent to, so nobody has to find
     * their way back. Android lets the bubble's service do that, so it works from the moment the bubble is on.
     */
    private object Return {
        private const val LOOK_AGAIN_MS = 400L
        private const val MOST_LOOKS = 750
        private val main = Handler(Looper.getMainLooper())

        fun watch(from: SetupActivity, step: Step) {
            stop()
            if (step != Step.BUBBLE && step != Step.UPDATES && step != Step.KEYBOARD) return
            val app = from.applicationContext
            val only = from.only
            var looks = 0
            main.postDelayed(object : Runnable {
                override fun run() {
                    val back = WhisperAccessibilityService.instance
                    if (back == null || !isSet(app, step)) {
                        if (looks++ < MOST_LOOKS) main.postDelayed(this, LOOK_AGAIN_MS)
                        return
                    }
                    try {
                        back.startActivity(Intent(app, SetupActivity::class.java).putExtra(EXTRA_STEP, step.name).putExtra(EXTRA_ONLY, only)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    } catch (_: Exception) {
                        // The person can still come back by hand.
                    }
                }
            }, LOOK_AGAIN_MS)
        }

        fun stop() = main.removeCallbacksAndMessages(null)

        private fun isSet(app: Context, step: Step) = when (step) {
            Step.UPDATES -> app.packageManager.canRequestPackageInstalls()
            Step.KEYBOARD -> Checkup.keyboard(app) != Checkup.Keyboard.OFF
            else -> true
        }
    }

    // --- Screens ---

    private fun render() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(20))
        }
        banner = UpdateBanner(this).also {
            page.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16) })
        }
        if (step != Step.WELCOME && !only) {
            page.addView(LinearProgressIndicator(this).apply {
                max = Step.TRY.ordinal
                progress = step.ordinal
                trackCornerRadius = dp(4)
                trackThickness = dp(6)
                trackColor = Look.LINE
                setIndicatorColor(*Look.FILL.take(1).toIntArray())
            })
            page.addView(body("Step ${step.ordinal} of ${Step.TRY.ordinal}", muted = true, top = 12))
        }
        when (step) {
            Step.WELCOME -> welcome(page, footer)
            Step.MICROPHONE -> microphone(page, footer)
            Step.BUBBLE -> bubble(page, footer)
            Step.KEY -> key(page, footer)
            Step.UPDATES -> updates(page, footer)
            Step.KEYBOARD -> keyboard(page, footer)
            Step.TRY -> tryIt(page, footer)
        }
        cardSteps(page)
        downloadLine = null
        if (!only && step != Step.WELCOME && step != Step.TRY) downloadLine = body("", muted = true, top = 20).also(page::addView)
        showDownload()
        if (step != shownStep && ValueAnimator.areAnimatorsEnabled()) {
            // Each step slides in from the way the person is going.
            page.translationX = dp(if (shownStep == null || step > shownStep!!) 28 else -28).toFloat()
            page.alpha = 0f
            page.animate().translationX(0f).alpha(1f).setDuration(Look.GLIDE_MS).setInterpolator(Look.EASE).start()
        }
        shownStep = step
        goBack.isEnabled = step.ordinal > 0 && !only
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Look.BACKGROUND)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(footer)
        })
    }

    private fun welcome(page: LinearLayout, footer: LinearLayout) {
        page.addView(OrbView(this), LinearLayout.LayoutParams(dp(150), dp(150)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8)
        })
        page.addView(title("Talk instead of typing"))
        page.addView(body("A mic bubble appears next to your keyboard in any app, and hides when the keyboard closes."))
        if (AppPrefs.isOnPhone(prefs()) && !PhoneBackup.isReady(this)) {
            if (PhoneBackup.downloading) page.addView(body("Your phone is getting its speech model, a free download of ${PhoneBackup.MODEL.sizeMb} MB. It carries on while you set up.", muted = true, top = 16))
            else {
                page.addView(note("Your phone needs one free download of ${PhoneBackup.MODEL.sizeMb} MB to turn your voice into text. It starts by itself on Wi-Fi."))
                page.addView(secondary("Download now on mobile data") { PhoneBackup.download(this); render() })
            }
        }
        page.addView(numbered(1, "Hold the bubble and talk."))
        page.addView(numbered(2, "Let go."))
        page.addView(numbered(3, "Your message appears in the text box, cleaned up. You press Send."))
        page.addView(body("Setup takes about 3 minutes. The steps are worded for your ${phone.name}, and each has a button to the right place.", top = 20))
        footer.addView(primary("Start setup") { next() })
    }

    private fun microphone(page: LinearLayout, footer: LinearLayout) {
        page.addView(title("Allow the microphone"))
        page.addView(body("The app listens only while you hold the bubble or lock it on."))
        if (micAllowed()) return done(page, footer)
        page.addView(numbered(1, "Tap the button below."))
        page.addView(numbered(2, "Choose \"While using the app\"."))
        val blocked = askedForMic &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO)
        if (blocked) {
            page.addView(note("Your phone has stopped asking. Tap the button, then Permissions, then Microphone, then \"Allow only while using the app\"."))
            footer.addView(primary("Open app settings") { leaveFor(SetupLinks.appInfo(this)) })
        } else {
            footer.addView(primary("Allow the microphone") {
                askedForMic = true
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            })
        }
    }

    private fun bubble(page: LinearLayout, footer: LinearLayout) {
        page.addView(title("Turn on the bubble"))
        page.addView(body("Android calls this an accessibility service. It lets the bubble sit over your keyboard and type for you."))
        if (isComplete(Step.BUBBLE)) return done(page, footer)
        page.addView(body("With our keyboard, it also reads the words on your screen to suggest better ones. Those stay on your phone and aren't saved.", muted = true))
        when (RestrictedSettings.stage(RestrictedSettings.isBlocked(this), triedSwitch, triedAllow)) {
            RestrictedSettings.Stage.GET_BLOCKED_FIRST -> {
                page.addView(note("Your phone will block this the first time. That's expected for an app from outside the Play Store, and the next screen fixes it."))
                page.addView(numbered(1, "Tap the button below."))
                page.addView(numbered(2, "Tap \"Hold to Talk\". If you don't see it, tap \"${phone.accessibilityGroup}\" first."))
                page.addView(numbered(3, "When \"${phone.blockedTitle}\" pops up, close it."))
                page.addView(numbered(4, "Come back to this app."))
                footer.addView(primary("Open accessibility settings") { openSwitch() })
            }
            RestrictedSettings.Stage.ALLOW -> {
                page.addView(note("Did your phone say \"${phone.blockedTitle}\"? Do this once to allow it."))
                page.addView(numbered(1, "Tap the button below to open this app's info page."))
                page.addView(numbered(2, "Tap the three dots in the top right corner."))
                page.addView(numbered(3, "Tap \"Allow restricted settings\" and confirm it's you."))
                page.addView(numbered(4, "Come back to this app."))
                page.addView(body("No three dots? Tap \"Try the switch again\", tap \"Hold to Talk\" so the popup shows, then come back here.", muted = true, top = 16))
                footer.addView(primary("Open app info") {
                    triedAllow = true
                    leaveFor(SetupLinks.appInfo(this))
                })
                footer.addView(quiet("Try the switch again") { openSwitch() })
            }
            RestrictedSettings.Stage.TURN_ON -> {
                page.addView(numbered(1, "Tap the button below."))
                page.addView(numbered(2, "Tap \"Hold to Talk\". If you don't see it, tap \"${phone.accessibilityGroup}\" first."))
                page.addView(numbered(3, "Turn the switch on and tap \"Allow\". This app comes back by itself."))
                footer.addView(primary("Open accessibility settings") { openSwitch() })
            }
        }
    }

    private fun pickKeyboard() {
        if (!isFinishing && hasWindowFocus()) (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
    }

    private fun keyboard(page: LinearLayout, footer: LinearLayout) {
        page.addView(title("Use the Hold to Talk keyboard"))
        page.addView(body("It works like the keyboard you know, with the mic built in. It's your choice: the bubble works with any keyboard."))
        val now = Checkup.keyboard(this)
        shownKeyboard = now
        val name = getString(helium314.keyboard.latin.R.string.english_ime_name)
        when (now) {
            Checkup.Keyboard.OFF -> {
                page.addView(numbered(1, "Tap the button below. It opens your phone's list of keyboards."))
                page.addView(numbered(2, "Turn on the switch next to \"$name\"."))
                page.addView(numbered(3, "Tap OK each time your phone asks. Android warns about every new keyboard."))
                page.addView(numbered(4, "This app comes back and asks which keyboard to use. Pick $name."))
                page.addView(body("By hand: ${phone.keyboardPath}.", muted = true, top = 16))
                footer.addView(primary("Open the keyboard list") { leaveFor(SetupLinks.keyboards()) })
            }
            Checkup.Keyboard.ON -> {
                page.addView(note("It's switched on. One thing left: make it the one you type with."))
                page.addView(numbered(1, "Tap the button below."))
                page.addView(numbered(2, "Pick \"$name\"."))
                page.addView(body("To switch back, do the same and pick your old keyboard.", muted = true, top = 16))
                footer.addView(primary("Choose the keyboard") { pickKeyboard() })
            }
            Checkup.Keyboard.IN_USE -> return done(page, footer)
        }
        footer.addView(quiet(if (only) "Not now" else "Keep my own keyboard") { next() })
    }

    private var downloadLine: TextView? = null
    private var wasReady: Boolean? = null

    /** Says how far the speech download is, and moves the last step along when it's done. */
    private fun showDownload() {
        val ready = PhoneBackup.isReady(this)
        downloadLine?.let {
            it.text = if (ready) "" else if (PhoneBackup.status.isEmpty()) "" else "Speech for your phone. ${PhoneBackup.status}"
            it.visibility = if (it.text.isEmpty()) View.GONE else View.VISIBLE
        }
        speechNote?.text = speechStatus()
        if (wasReady == false && ready && (step == Step.TRY || step == Step.WELCOME)) render()
        wasReady = ready
    }

    private var speechNote: TextView? = null
    private fun speechStatus() = PhoneBackup.status.ifEmpty { "It's a one-time, free download of ${PhoneBackup.MODEL.sizeMb} MB, so your phone can turn your voice into text by itself." }

    private fun openSwitch() {
        triedSwitch = true
        triedAllow = false
        leaveFor(*SetupLinks.accessibility(this))
    }

    private fun key(page: LinearLayout, footer: LinearLayout) {
        page.addView(title(if (AppPrefs.geminiApiKey(prefs()).isBlank()) "Add your free Google key" else "Your Google key"))
        page.addView(body("Recommended, not required. With a key, Google Gemini writes your words. It gets more of them right, tidies messy sentences better, and knows other languages."))
        val saved = AppPrefs.geminiApiKey(prefs())
        if (saved.isNotBlank() && keyMessage.isEmpty()) {
            page.addView(body(if (prefs().getBoolean(AppPrefs.KEY_USE_LOCAL, false)) "Your key is saved, but speech is set to stay on this phone." else "Google writes your words now. Offline, your phone takes over.", top = 12))
            done(page, footer)
            page.addView(secondary("Use a different key") {
                prefs().edit().remove(AppPrefs.KEY_GEMINI_API_KEY).apply()
                render()
            })
            return
        }
        page.addView(body("It takes about 2 minutes and you don't need a credit card.", muted = true, top = 12))
        page.addView(numbered(1, "Tap \"Get my free key\" below and sign in with your Google account."))
        page.addView(numbered(2, "First time there? Accept Google's terms. Google then often makes a key for you."))
        page.addView(numbered(3, "See a key in the list? Tap it. If not, tap \"Create API key\"."))
        page.addView(numbered(4, "Tap the copy button next to the key. It starts with AQ. or AIza."))
        page.addView(numbered(5, "Come back to this app. The key goes in and gets checked by itself."))
        if (keyMessage.isNotEmpty()) page.addView(note(keyMessage))
        page.addView(body("Don't turn on billing if you want it to stay free. On the free plan, Google may use what you say to improve its products, so avoid private customer details.", muted = true, top = 16))
        val beenThere = keyMessage.isNotEmpty() || GeminiKey.visited
        val get = { GeminiKey.visited = true; leaveFor(Intent(Intent.ACTION_VIEW, Uri.parse(SetupLinks.GEMINI_KEYS))) }
        when {
            checkingKey -> footer.addView(primary("Checking your key...") {}.apply { isEnabled = false })
            beenThere -> {
                footer.addView(primary("Paste my key") { pasteKey() })
                footer.addView(quiet("Get my free key") { get() })
            }
            else -> {
                footer.addView(primary("Get my free key") { get() })
                footer.addView(quiet("I already copied one") { pasteKey() })
            }
        }
        footer.addView(quiet("Not now") { keyMessage = ""; next() })
    }

    private fun updates(page: LinearLayout, footer: LinearLayout) {
        page.addView(title("Turn on automatic updates"))
        page.addView(body("New versions download and install by themselves in the background. You won't need to visit a website again."))
        if (isComplete(Step.UPDATES)) return done(page, footer)
        page.addView(numbered(1, "Tap the button below."))
        page.addView(numbered(2, "Turn on \"Allow from this source\". This app comes back by itself."))
        page.addView(body("You only hear about an update if your phone insists on a tap.", muted = true, top = 16))
        footer.addView(primary("Allow updates") { leaveFor(SetupLinks.allowUpdates(this)) })
        footer.addView(quiet("Skip for now") { next() })
    }

    private fun tryIt(page: LinearLayout, footer: LinearLayout) {
        page.addView(title("Try it"))
        speechNote = null
        val missing = listOf(Step.MICROPHONE, Step.BUBBLE).firstOrNull { !isComplete(it) }
        if (missing != null) {
            val what = when (missing) {
                Step.MICROPHONE -> "the microphone is off"
                else -> "the bubble is off"
            }
            page.addView(note("It won't work yet because $what."))
            page.addView(secondary("Fix this") { go(missing) })
        } else if (AppPrefs.isOnPhone(prefs()) && !PhoneBackup.isReady(this)) {
            page.addView(body(if (PhoneBackup.downloading) "Almost there. Your phone is getting its speech model, and this page moves on by itself."
                else "One thing left: your phone needs its speech model."))
            page.addView(note(speechStatus()).also { speechNote = it as TextView })
            if (!PhoneBackup.downloading) page.addView(secondary("Download, ${PhoneBackup.MODEL.sizeMb} MB") { PhoneBackup.download(this); render() })
        } else {
            page.addView(numbered(1, "Tap the box below so your keyboard opens."))
            val ours = Checkup.keyboard(this) == Checkup.Keyboard.IN_USE
            page.addView(numbered(2, (if (ours) "Tap the mic at the top right of the keyboard" else "Hold the mic bubble") + " and say: \"Um, let's meet Tuesday, actually Thursday.\""))
            page.addView(numbered(3, "${if (ours) "Tap the mic again" else "Let go"}. You should see: \"Let's meet Thursday.\""))
            val input = EditText(this).apply {
                background = Look.card(context)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                setTextColor(Look.INK)
                setHintTextColor(Look.MUTED)
                hint = "Tap here first"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
                gravity = Gravity.TOP or Gravity.START
            }
            page.addView(input, spaced(16))
            if (!ours) page.addView(body("Tip: tap the bubble once to keep listening without holding it. Tap again to finish. Drag it to move it.", muted = true, top = 16))
        }
        footer.addView(primary("Finish") { finishSetup() })
    }

    private fun done(page: LinearLayout, footer: LinearLayout) {
        page.addView(TextView(this).apply {
            text = "✓ Done"
            textSize = 20f
            setTextColor(Look.ACCENT)
        }, spaced(20))
        footer.addView(primary(if (only) "Done" else "Continue") { next() })
    }

    // --- Gemini key ---

    private fun copied(): String {
        val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        return clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
    }

    private fun pasteKey() {
        val key = copied()
        if (!GeminiKey.looksValid(key)) {
            keyMessage = "That doesn't look like a key. On the Google page, tap the copy button next to your key, then try again."
            render()
            return
        }
        checkingKey = true
        keyMessage = ""
        render()
        GeminiKey.check(key) { problem ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                checkingKey = false
                if (problem == null) {
                    prefs().edit()
                        .putString(AppPrefs.KEY_GEMINI_API_KEY, key)
                        .putString(AppPrefs.KEY_STT_PROVIDER, AppPrefs.PROVIDER_GEMINI)
                        .putBoolean(AppPrefs.KEY_USE_LOCAL, false)
                        .apply()
                    if (step == Step.KEY) render()
                } else {
                    keyMessage = problem
                    if (step == Step.KEY) render()
                }
            }
        }
    }

    // --- Building blocks ---

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 27f
        typeface = Look.strong(context)
        letterSpacing = -0.02f
        setTextColor(Look.INK)
        setPadding(0, dp(12), 0, dp(12))
    }

    private fun body(text: String, muted: Boolean = false, top: Int = 0) = TextView(this).apply {
        this.text = text
        textSize = if (muted) 15f else 17f
        setLineSpacing(dp(3).toFloat(), 1f)
        setTextColor(if (muted) Look.MUTED else Look.INK)
        setPadding(0, dp(top), 0, 0)
    }

    private fun numbered(n: Int, text: String): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        addView(TextView(context).apply {
            this.text = "$n"
            textSize = 15f
            typeface = Look.strong(context)
            gravity = Gravity.CENTER
            setTextColor(Look.ACCENT)
            background = Look.box(context, Look.TINT, 14f)
        }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
        addView(body(text).apply { textSize = 15.5f }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        tag = STEP_ROW
    }

    /** Puts each run of numbered steps in one card. */
    private fun cardSteps(page: LinearLayout) {
        var i = 0
        while (i < page.childCount) {
            if (page.getChildAt(i).tag != STEP_ROW) { i++; continue }
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            while (i < page.childCount && page.getChildAt(i).tag == STEP_ROW) {
                val row = page.getChildAt(i)
                page.removeViewAt(i)
                card.addView(row)
            }
            Look.asCard(card)
            page.addView(card, i++, spaced(18))
        }
    }

    private fun note(text: String): View = body(text).apply {
        textSize = 15f
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Look.CARD_CORNER * resources.displayMetrics.density
            setColor(Look.TINT)
        }
        layoutParams = spaced(20)
    }

    private fun primary(text: String, onClick: () -> Unit) =
        Parts(this).button(text, onClick = onClick).apply { layoutParams = spaced(0) }

    private fun secondary(text: String, onClick: () -> Unit) =
        Parts(this).button(text, Parts.Kind.SOFT, onClick = onClick).apply { layoutParams = spaced(12) }

    private fun quiet(text: String, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            this.text = text
            textSize = 15f
            typeface = Look.strong(context)
            setTextColor(Look.ACCENT)
            layoutParams = spaced(4)
            setOnClickListener { onClick() }
        }

    private fun spaced(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun micAllowed() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun prefs() = getSharedPreferences(AppPrefs.PREFS_NAME, MODE_PRIVATE)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
}

/** Checks a pasted Gemini key without spending anything: it only lists the available models. */
object GeminiKey {
    private val client get() = Net.client

    /** The person has been to Google's page, so pasting comes next. */
    var visited = false

    fun looksValid(key: String) = key.length in 20..200 && key.none { it.isWhitespace() } && "://" !in key

    /** Sure enough to check it without being asked: every Google key starts in one of these ways. */
    fun looksCopied(key: String) = looksValid(key) && (key.startsWith("AIza") || key.startsWith("AQ."))

    internal fun problemFor(httpCode: Int): String? = when (httpCode) {
        in 200..299 -> null
        400, 401, 403 -> "Google didn't accept that key. Copy it again from the Google page, or create a new one."
        429 -> "Google is limiting requests right now. Wait a minute and try again."
        else -> "Google isn't responding properly right now (error $httpCode). Try again in a minute."
    }

    fun check(key: String, done: (String?) -> Unit) {
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1")
            .header("x-goog-api-key", key)
            .build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) =
                done("Couldn't reach Google. Check your internet connection and try again.")

            override fun onResponse(call: Call, response: Response) = response.use { done(problemFor(it.code)) }
        })
    }
}
