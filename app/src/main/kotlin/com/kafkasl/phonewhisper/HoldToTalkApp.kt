package com.kafkasl.phonewhisper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import helium314.keyboard.keyboard.KeyboardLook
import helium314.keyboard.latin.App
import helium314.keyboard.latin.suggestions.Conversation
import helium314.keyboard.latin.translate.Translate
import helium314.keyboard.latin.typed.LastTyped
import helium314.keyboard.latin.voice.KeyboardDictation

/** Starts the keyboard's parts and gives its mic key the same dictation as the bubble. */
class HoldToTalkApp : App() {
    override val preparesAtStart get() = false

    override fun onCreate() {
        // Before the keyboard starts, which reads it for its default theme. No screen has turned Look dark yet,
        // so these are the light colors, and "night" holds the dark ones.
        KeyboardLook.current = KeyboardLook(
            accent = Look.ACCENT, onAccent = Look.ON_FILL, keyboard = Look.KEYBOARD, key = Look.KEY, sideKey = Look.KEY_SIDE,
            keyCorner = Look.KEY_CORNER, ink = Look.INK, muted = Look.MUTED, screen = Look.BACKGROUND, card = Look.CARD,
            line = Look.LINE, tint = Look.TINT, fill = Look.FILL, off = Look.OFF, danger = Look.DANGER, font = Look::regular, strongFont = Look::strong, mic = { Look.mic(disc = Look.KEY) }, onMic = Look.INK,
            micFinishing = { Look.mic(Look.RING_FINISHING, Look.KEY) },
            action = Look.KEY_ENTER, onAction = Look.ON_KEY_ENTER,
            night = KeyboardLook(
                accent = Look.KEY_ENTER, onAccent = Look.ON_KEY_ENTER, keyboard = Look.NIGHT_KEYBOARD, key = Look.NIGHT_KEY,
                sideKey = Look.NIGHT_KEY_SIDE, keyCorner = Look.KEY_CORNER, ink = Look.NIGHT_INK, muted = Look.NIGHT_MUTED,
                screen = Look.NIGHT_KEYBOARD, card = Look.NIGHT_KEY, sheet = Sheet.SHEET_NIGHT, line = Look.NIGHT_LINE.toInt(),
                tint = Look.NIGHT_TINT.toInt(), fill = Look.FILL, off = Look.NIGHT_OFF.toInt(), danger = Look.NIGHT_DANGER.toInt(),
                action = Look.KEY_ENTER, onAction = Look.ON_KEY_ENTER, dark = true, font = Look::regular, strongFont = Look::strong,
                mic = { Look.mic(disc = Look.NIGHT_KEY) }, onMic = Look.NIGHT_INK,
                micFinishing = { Look.mic(Look.RING_FINISHING, Look.NIGHT_KEY) }
            )
        )
        val users = getSystemService(UserManager::class.java)
        // The choice can't be read between a restart and the first unlock.
        KeyboardLook.picked = { if (users.isUserUnlocked) Look.picked(this) else null }
        super.onCreate()
        KeyboardDictation.factory = ::MicKeyDictation
        KeyboardDictation.corrections = ::followFixes
        Translate.service = Translator
        KeyboardDictation.onKeyboardOpen = {
            if (users.isUserUnlocked) {
                StartTone.ready(this)
                KeyboardUpdates.onKeyboardOpen(this)
            }
        }
        KeyboardDictation.onMicTouched = { if (users.isUserUnlocked) StartTone.touched(this) }
        LastTyped.isAllowedApp = { it !in DictationPrefs.blockedApps(getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)) }
        Conversation.reader = { app, done ->
            WhisperAccessibilityService.instance?.readChat(app, done) ?: Conversation.failed("not possible, the bubble is off")
        }
    }
}

/** Keeps the app up to date for people who only use the keyboard. With the bubble on, the bubble does it. */
internal object KeyboardUpdates {
    /** Long enough to be sure that the phone was put away, and not just turned off and on. */
    private const val AFTER_SCREEN_OFF_MS = 10_000L
    private val main = Handler(Looper.getMainLooper())
    private var listening = false

    fun onKeyboardOpen(app: Context) {
        if (WhisperAccessibilityService.instance != null) return
        if (!listening) {
            listening = true
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    main.postDelayed({ installWhenAway(app) }, AFTER_SCREEN_OFF_MS)
                }
            }, IntentFilter(Intent.ACTION_SCREEN_OFF))
        }
        // Not in the way of the keyboard that is opening.
        Net.later { Updater.checkIfDue(app) }
    }

    /** An update restarts the keyboard, so it waits until the screen is off and nobody dictates. */
    internal fun installWhenAway(app: Context) {
        if (WhisperAccessibilityService.instance != null || MicKeyDictation.running != null || Repair.isWorking() || PhoneBackup.downloading) return
        if (app.getSystemService(PowerManager::class.java).isInteractive || !Updater.hasUpdate(app)) return
        Updater.installQuietly(app)
    }
}

/** Learns from fixes to words the mic key typed, by the same rules as the bubble. */
internal fun followFixes(context: Context, said: String, read: () -> String?): KeyboardDictation.Corrections? {
    if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return null
    val prefs = context.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    if (!Learner.isOn(prefs)) return null
    val watcher = FixWatcher(read, said) { fixes ->
        fixes.forEach { Learner.learn(prefs, it) }
        Diag.log(context, "learned from ${fixes.size} fixes")
    }
    return object : KeyboardDictation.Corrections {
        override fun check() = watcher.check()
        override fun finish() = watcher.finish()
    }
}

/** Runs a [DictationSession] for the keyboard. */
internal class MicKeyDictation(
    private val context: Context,
    private val field: KeyboardDictation.Field,
    private val listener: KeyboardDictation.Listener
) : KeyboardDictation, DictationSession.Listener {

    private var session: DictationSession? = null

    override fun start(): Boolean {
        // The key and settings can't be read between a restart and the first unlock.
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) {
            listener.onError("Unlock your phone first", false, null)
            return false
        }
        val started = DictationSession(context, this, field.textBefore, field.appPackage) { app, done ->
            // Android lets only the bubble's service see the screen
            WhisperAccessibilityService.instance?.readChat(app, done)
        }
        session = started
        running = this
        return started.start().also { if (it) showPill() else running = null }
    }

    /** The same pill around the camera as with the bubble. It needs the bubble to be switched on. */
    private fun showPill() {
        val service = WhisperAccessibilityService.instance ?: return
        service.lendPill(this, session?.meter) { session?.stop() }
    }

    private fun closePill() {
        if (running === this) running = null
        WhisperAccessibilityService.instance?.returnPill(this)
    }

    override fun stop() { session?.stop() }
    override fun cancel() {
        session?.cancel()
        closePill()
    }
    override fun retry() {
        running = this
        session?.retry()
    }

    override fun onListening() = listener.onListening()
    override fun onHearing(hearing: KeyboardDictation.Hearing) = listener.onHearing(hearing)
    override fun onPartial(text: String) = listener.onPartial(text)
    override fun onWorking() {
        WhisperAccessibilityService.instance?.lentPillThinks(this)
        listener.onWorking()
    }
    override fun onFinal(text: String, raw: String) {
        closePill()
        listener.onFinal(text)
    }
    override fun onBetter(text: String) = listener.onBetter(text)
    override fun onNothing() {
        closePill()
        listener.onNothing()
    }

    override fun onError(problem: Problem.Explained, canRetry: Boolean) {
        closePill()
        val screen = when (problem.fix) {
            Problem.Fix.KEY -> setup(SetupActivity.Step.KEY)
            Problem.Fix.MICROPHONE -> setup(SetupActivity.Step.MICROPHONE)
            Problem.Fix.BACKUP -> Intent(context, MainActivity::class.java).putExtra(PhoneBackup.EXTRA_OFFER, true)
            Problem.Fix.NONE -> null
        }
        listener.onError(problem.short, canRetry, screen?.let {
            Runnable { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        })
    }

    private fun setup(step: SetupActivity.Step) =
        Intent(context, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_STEP, step.name)

    companion object {
        /** The dictation that still listens or writes. */
        @Volatile internal var running: MicKeyDictation? = null
    }
}
