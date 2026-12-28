package com.kafkasl.phonewhisper

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import helium314.keyboard.latin.suggestions.Conversation
import com.voicerewriter.textproc.VocabEntry
import okhttp3.Call
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs

class WhisperAccessibilityService : AccessibilityService() {

    companion object {
        var instance: WhisperAccessibilityService? = null
        private const val TAG = "PhoneWhisper"
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_BYTES = 1024 // 32 ms of 16 kHz mono 16-bit PCM

        private const val BTN_DP = 50
        private const val PAD_DP = 14
        private const val RING_DP = 50
        private const val MARGIN_DP = 6
        private const val DRAG_THRESHOLD_DP = 24
        /** Gboard's toolbar is about as tall as the bubble, so this centres one on the other. */
        private const val TOOLBAR_OFFSET_DP = 1
        /** How long to wait for Google's cleanup when no words are in the box yet, and when they already are. */
        private const val CLEANUP_WAIT_MS = 1500L
        private const val POLISH_WAIT_MS = 5000L
        /** Less voice than this, with no words from Google, isn't worth asking a second time. */
        private const val WORTH_ASKING_MS = 400
        private const val WORTH_SAVING_MS = 1000
        private const val MOST_RECONNECTS = 4
        /** How long a box has to stay as it is before missing words are filled in. */
        private const val STILL_MS = 700L
        private const val MOST_PUT_BACKS = 40
        /** Speech services make up a word or two out of a hum, not more. */
        private const val MADE_UP_WORDS = 3
        /** The shortest time between two changes to the message box. */
        private const val LIVE_TYPING_MS = 80L
        private const val MIN_KEYBOARD_DP = 90
        private const val UPDATE_TICK_MS = 60_000L
        private const val IDLE_ALPHA = 0.6f
        private const val LONG_PRESS_MS = 280L

        private val COLOR_RECORDING get() = Look.DANGER
        private val COLOR_PRIMARY get() = Look.ACCENT
        private val COLOR_RING get() = Look.INK
        private val COLOR_TEXT_PRIMARY get() = Look.INK
    }

    private enum class State { IDLE, RECORDING, POLISHING, ERROR_RETRY }

    private var state = State.IDLE
    private val sessionGen = AtomicLong(0L)
    private val recordingActive = AtomicBoolean(false)

    // Overlay views & layout params
    private var dockView: LinearLayout? = null
    private var dockParams: WindowManager.LayoutParams? = null
    private var micButton: ImageView? = null
    private var micBadge: TextView? = null
    private var spinner: ProgressBar? = null
    private var holdRing: View? = null

    private var stage: OrbStage? = null

    /** A dictation from our own keyboard, which borrows the pill while it runs. */
    private class Guest(val owner: Any, val stop: () -> Unit)
    private var guest: Guest? = null
    private var fingerDown = false


    // Active dictation session state
    private var activePreset: ShortcutPreset = ShortcutStore.defaults().first()
    private var activeClipId: String = ""
    private var activeContext: ScreenContext? = null
    private var audioRecord: AudioRecord? = null
    private var wavRecorder: PcmWavFileRecorder? = null
    private var liveSession: LiveStreamSession? = null
    private var activeRestCall: Call? = null
    private var activeCleanupCall: Call? = null
    private var streamFailedDuringRecording = false
    /** What was heard before the live connection dropped and came back. */
    @Volatile private var wordsBeforeDrop = ""
    private var streamQuotaExceeded = false
    private var liveTyper: LiveTyper? = null
    private var timings = Timings()
    private var nextLiveWrite = 0L
    /** True when this dictation stays on the phone, by choice or because Google can't be used. */
    private var onPhone = false
    private var liveWords = ""
    private var partialCount = 0
    private val typeLive = Runnable { typeLiveWords() }
    private val typing = Executors.newSingleThreadExecutor { Thread(it, "live-typing").apply { isDaemon = true } }
    private var latestCommittedText = ""
    private var latestInterimText = ""
    private var lastLiveDraftText = ""
    private var failedClip: SavedClip? = null
    private var recordingStartMs = 0L
    private var targetPackage = ""
    private var pendingRaw: String? = null
    private var lastInserted: String? = null
    private var imeTop = 0
    /** Where the bubble rests with no keyboard up, and how far from the keyboard's top edge when one is. */
    private var freeY = 0
    private var keyboardOffset = 0
    /** True once the person has put the bubble somewhere themselves. Until then it finds its own place. */
    private var placedByHand = false
    /** The keyboard whose keys were last looked at, so that happens once for each size of it. */
    private var knownKeyboard = ""
    private var edgeLeft = false
    @Volatile private var audioPeak = 0
    @Volatile private var voiceFocus: VoiceFocus? = null
    private var updateOffered = false
    private var crossShown = false

    private val refreshDock = Runnable { updateDockForKeyboard() }
    private val recheckDock = Runnable { updateDockForKeyboard() }

    /** Keeps the app up to date without anyone noticing. Sleeps until the next check is due, and pauses while the phone sleeps. */
    private val updateTicker = object : Runnable {
        override fun run() {
            val service = this@WhisperAccessibilityService
            // First, because a check that is still running holds back an install.
            installWhenQuiet()
            Updater.checkIfDue(service)
            wakeIn(if (Updater.hasUpdate(service)) UPDATE_TICK_MS else maxOf(UPDATE_TICK_MS, Updater.untilDue(service)))
        }

        fun wakeIn(ms: Long) {
            handler.removeCallbacks(this)
            handler.postDelayed(this, ms)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            installWhenQuiet()
        }
    }

    val isDictating get() = state == State.RECORDING || state == State.POLISHING

    /** Ends a recording the way its time limit does, so the words land. */
    fun finishDictation() { if (state == State.RECORDING) stopRecordingAndFinalize() }

    /** An update restarts this app, so it waits until nobody is typing, dictating or looking at it. */
    private fun installWhenQuiet() {
        if (state != State.IDLE || MicKeyDictation.running != null || Repair.isWorking() || PhoneBackup.downloading || !Updater.hasUpdate(this) || keyboardWindow() != null) return
        Updater.installQuietly(this)
    }

    // Local transcription engine (lazy)

    private val handler = Handler(Looper.getMainLooper())
    private val timerTicker = object : Runnable {
        override fun run() {
            if (state == State.RECORDING) {
                val sec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(0)
                if (sec >= DictationPrefs.maxSeconds(prefs())) {
                    stopRecordingAndFinalize()
                    return
                }
                handler.postDelayed(this, 500L)
            }
        }
    }

    private val dp get() = resources.displayMetrics.density
    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels

    override fun onServiceConnected() {
        instance = this
        Look.apply(this)
        Look.follow(this)
        Diag.log(this, "bubble started, version ${BuildConfig.VERSION_NAME}")
        showOverlays()
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        scheduleDockRefresh()
        Net.prepare()
        Updater.onReady = { handler.post { installWhenQuiet(); updateTicker.wakeIn(UPDATE_TICK_MS) } }
        handler.postDelayed(updateTicker, 5_000L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = scheduleDockRefresh()

    private fun scheduleDockRefresh() {
        handler.removeCallbacks(refreshDock)
        handler.postDelayed(refreshDock, 60L)
        // Phones often announce a closing keyboard before it is really gone.
        handler.removeCallbacks(recheckDock)
        handler.postDelayed(recheckDock, 700L)
    }

    /** Puts the bubble on the keyboard's own toolbar while one is up, and at the screen edge otherwise. */
    private fun updateDockForKeyboard() {
        val dock = dockView ?: return
        if (state != State.IDLE) return
        val ime = keyboardWindow()
        val locked = (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
        if (locked || ime != null && isOwnKeyboard() || !isDictationAllowedHere() || (ime == null && !DictationPrefs.alwaysShow(prefs()))) {
            dock.visibility = View.GONE
            return
        }
        val bounds = Rect().also { ime?.getBoundsInScreen(it) }
        // A floating or full-screen keyboard reports bounds that say nothing useful about where it sits.
        imeTop = if (ime != null && bounds.top > screenH / 4) bounds.top else 0
        dock.alpha = if (ime == null) IDLE_ALPHA else 1f
        if (ime != null && imeTop > 0 && !placedByHand) findSpot(ime, bounds)
        placeDock()
        if (dock.visibility != View.VISIBLE) {
            StartTone.ready(this)
            dock.visibility = View.VISIBLE
            dockView?.getChildAt(0)?.let(::popIn)
            Updater.checkIfDue(this)
        }
    }

    /** Works out where this keyboard has room for the bubble. Reading its keys can be slow, so not on the main thread. */
    private fun findSpot(ime: AccessibilityWindowInfo, bounds: Rect) {
        val box = findFocusedEditableNode()?.let { node -> Rect().also(node::getBoundsInScreen) }
        val which = "$bounds $box ${Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)}"
        if (which == knownKeyboard) return
        knownKeyboard = which
        typing.execute {
            val row = try { KeyboardSpot.firstRow(KeyboardSpot.keysOf(ime.root, dp, screenW), dp) } catch (_: RuntimeException) { null }
            val offset = KeyboardSpot.offset(bounds.top, row, box, (RING_DP * dp).toInt(), dp)
            handler.post {
                if (placedByHand || which != knownKeyboard || offset == keyboardOffset) return@post
                Diag.log(this, "bubble spot: first keys ${row?.minus(bounds.top) ?: "unknown"}, offset $offset")
                keyboardOffset = offset
                if (state == State.IDLE) placeDock()
            }
        }
    }

    /** Puts the bubble back where it goes by itself: top right, on the keyboard. */
    fun resetSpot() {
        prefs().edit().remove(AppPrefs.KEY_OVERLAY_EDGE_LEFT).remove(AppPrefs.KEY_OVERLAY_Y)
            .remove(AppPrefs.KEY_OVERLAY_KEYBOARD_OFFSET).apply()
        loadSpot()
        placeDock()
        scheduleDockRefresh()
    }

    private fun loadSpot() {
        val usual = (TOOLBAR_OFFSET_DP * dp).toInt()
        edgeLeft = prefs().getBoolean(AppPrefs.KEY_OVERLAY_EDGE_LEFT, false)
        freeY = prefs().getInt(AppPrefs.KEY_OVERLAY_Y, screenH / 2 - (RING_DP * dp).toInt() / 2)
        keyboardOffset = prefs().getInt(AppPrefs.KEY_OVERLAY_KEYBOARD_OFFSET, usual)
        placedByHand = keyboardOffset != usual
        knownKeyboard = ""
    }

    fun refreshBubble() = scheduleDockRefresh()

    val isListening get() = state == State.RECORDING

    /** The Quick Settings button. The panel closes first, so the app underneath is the one that gets the words. */
    fun onTile() {
        if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        handler.postDelayed({ onMicTap() }, if (state == State.IDLE) 450L else 0L)
    }

    /** This app's own keyboard has a mic key, so the bubble would only be in the way. */
    private fun isOwnKeyboard() =
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty().startsWith("$packageName/")

    /** The keyboard, if it is really on screen. A closed one can linger as an empty window or a thin strip. */
    private fun keyboardWindow(): AccessibilityWindowInfo? = windows.firstOrNull { w ->
        w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
            Rect().also(w::getBoundsInScreen).let { it.height() >= MIN_KEYBOARD_DP * dp && it.top < screenH - MIN_KEYBOARD_DP * dp }
    }

    private fun placeDock() {
        val dock = dockView ?: return
        val params = dockParams ?: return
        val x = edgeX(edgeLeft)
        val y = clampY(if (imeTop > 0) imeTop + keyboardOffset else freeY)
        if (params.x == x && params.y == y) return
        params.x = x
        params.y = y
        (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(dock, params)
    }

    private fun edgeX(left: Boolean): Int {
        val margin = (MARGIN_DP * dp).toInt()
        return if (left) margin else screenW - (RING_DP * dp).toInt() - margin
    }

    /** Keeps the bubble on screen, and no lower than the keyboard's toolbar so it never covers a letter. */
    private fun clampY(y: Int): Int {
        val lowest = if (imeTop > 0) imeTop + (TOOLBAR_OFFSET_DP * dp).toInt() else screenH - ((RING_DP + MARGIN_DP) * dp).toInt()
        return y.coerceIn(statusBarHeight(), lowest.coerceAtLeast(statusBarHeight()))
    }

    private fun isDictationAllowedHere(node: AccessibilityNodeInfo? = findFocusedEditableNode()): Boolean {
        val pkg = node?.packageName?.toString() ?: activeAppPackage()
        return node?.isPassword != true && pkg !in DictationPrefs.blockedApps(prefs())
    }

    private val chatReader = Executors.newSingleThreadExecutor { Thread(it, "chat-reader").apply { isDaemon = true } }

    /** Reads the chat for our keyboard's suggestions. The text stays in memory on the phone. */
    fun readChat(app: String, done: (String) -> Unit) {
        if (app in DictationPrefs.blockedApps(prefs())) return Conversation.failed("off in this app")
        if (chatReader.isShutdown) return Conversation.failed("the bubble is stopping")
        chatReader.execute {
            val text = try {
                // the keyboard itself can be the active window
                val root = rootInActiveWindow?.takeIf { it.packageName?.toString() == app }
                    ?: windows.firstNotNullOfOrNull { window -> window.root?.takeIf { it.packageName?.toString() == app } }
                root?.let(ScreenContextCapture::visibleText)
            } catch (_: RuntimeException) { null } // the screen changed while reading
            if (text == null) Conversation.failed("Android didn't show the app's screen") else done(text)
        }
    }

    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        recolor()
    }

    /** Gives the bubble its light or dark colors. */
    fun recolor() {
        Look.follow(this)
        val button = micButton ?: return
        val cross = crossShown
        crossShown = !cross
        showCross(cross)
        button.invalidate()
        stage?.invalidate()
    }

    override fun onDestroy() {
        cancelActiveSession(silent = true, keepWords = true)
        repairs.values.forEach { it.stop() }
        instance = null
        chatReader.shutdownNow()
        Updater.onReady = null
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        removeOverlays()
        super.onDestroy()
    }

    fun reloadModel() { thread { PhoneBackup.load(this) } }

    // --- Overlays ---

    private fun showOverlays() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createDockOverlay(wm)
        stage = OrbStage(this, wm,
            onFinish = finish@{
                guest?.let { return@finish it.stop() }
                val shown = closeHint()
                if (shown != null) (shown.action ?: shown.then).invoke()
                else if (state == State.RECORDING) stopRecordingAndFinalize()
            },
            // The keyboard owns its text box, so swiping the pill away only stops there, and the words stay.
            onCancel = { guest?.stop?.invoke() ?: closeHint()?.then?.invoke() ?: onCancelClicked() })
    }

    private fun createDockOverlay(wm: WindowManager) {
        val buttonSize = (BTN_DP * dp).toInt()
        val ringSize = (RING_DP * dp).toInt()
        val pad = (PAD_DP * dp).toInt()

        val holdRingView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x00000000)
                setStroke((2.5f * dp).toInt(), COLOR_PRIMARY)
            }
            visibility = View.GONE
        }

        val ring = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(COLOR_RING)
            visibility = View.GONE
        }

        val img = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            imageTintList = ColorStateList.valueOf(Look.INK)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(pad, pad, pad, pad)
            background = Look.mic()
        }


        val badge = TextView(this).apply {
            textSize = 9f
            typeface = Look.strong(context)
            setTextColor(COLOR_TEXT_PRIMARY)
            setPadding((4 * dp).toInt(), (1 * dp).toInt(), (4 * dp).toInt(), (1 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 6 * dp
                setColor(COLOR_PRIMARY)
                setStroke((1.5f * dp).toInt(), Look.BACKGROUND)
            }
            visibility = View.GONE
        }

        val micWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ringSize, ringSize)
            addView(holdRingView, FrameLayout.LayoutParams(ringSize, ringSize, Gravity.CENTER))
            addView(ring, FrameLayout.LayoutParams(ringSize, ringSize, Gravity.CENTER))
            addView(img, FrameLayout.LayoutParams(buttonSize, buttonSize, Gravity.CENTER))
            addView(badge, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ))
        }

        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(micWrap)
        }

        loadSpot()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            fromScreenEdge()
            gravity = Gravity.TOP or Gravity.START
            x = edgeX(edgeLeft)
            y = clampY(freeY)
        }

        dock.visibility = View.GONE
        attachMicGestures(micWrap, dock, params, wm)

        wm.addView(dock, params)
        dockView = dock
        dockParams = params
        micButton = img
        micBadge = badge
        spinner = ring
        holdRing = holdRingView
    }

    private fun attachMicGestures(
        micWrap: FrameLayout,
        dock: LinearLayout,
        params: WindowManager.LayoutParams,
        wm: WindowManager
    ) {
        val ringSize = (RING_DP * dp).toInt()
        val margin = (MARGIN_DP * dp).toInt()

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        // 0=none, 1=pressed, 2=dragging, 3=holding to talk
        var gestureMode = 0
        // True when this press started the recording, so a quick tap locks it on instead of stopping it.
        var startedByPress = false
        var trigger = DictationPrefs.Trigger.BOTH

        val holdRunnable = Runnable {
            if (gestureMode == 1 && startedByPress && state == State.RECORDING) {
                gestureMode = 3
            }
        }

        micWrap.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fingerDown = true
                    startX = params.x
                    startY = params.y
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    gestureMode = 1
                    startedByPress = false
                    trigger = DictationPrefs.trigger(prefs())
                    // Before anything else: getting ready to record takes long enough to hear.
                    if (state == State.IDLE) StartTone.touched(this)
                    if (state == State.IDLE && trigger != DictationPrefs.Trigger.TAP) {
                        // Listen from the first touch so the opening word is never clipped.
                        startRecording(ShortcutStore.defaultPreset(prefs()))
                        startedByPress = state == State.RECORDING
                        if (startedByPress) {
                            holdRing?.visibility = View.VISIBLE
                            handler.postDelayed(holdRunnable, LONG_PRESS_MS)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (gestureMode == 1 && abs(dx) + abs(dy) >= DRAG_THRESHOLD_DP * dp) {
                        handler.removeCallbacks(holdRunnable)
                        holdRing?.visibility = View.GONE
                        gestureMode = 2
                        if (state == State.IDLE || startedByPress) StartTone.hush()
                        if (startedByPress) cancelActiveSession(silent = true)
                    }
                    if (gestureMode == 2) {
                        params.x = (startX + dx.toInt()).coerceIn(margin, screenW - ringSize - margin)
                        params.y = clampY(startY + dy.toInt())
                        wm.updateViewLayout(dock, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    fingerDown = false
                    updateDockVisuals()
                    handler.removeCallbacks(holdRunnable)
                    holdRing?.visibility = View.GONE
                    val finished = gestureMode
                    gestureMode = 0

                    when (finished) {
                        1 -> when {
                            startedByPress && ev.actionMasked == MotionEvent.ACTION_CANCEL ->
                                cancelActiveSession(silent = true)
                            startedByPress && trigger == DictationPrefs.Trigger.HOLD -> {
                                cancelActiveSession(silent = true)
                            }
                            !startedByPress && ev.actionMasked == MotionEvent.ACTION_UP -> onMicTap()
                        }
                        2 -> {
                            edgeLeft = (params.x + ringSize / 2) < screenW / 2
                            if (imeTop > 0) { keyboardOffset = params.y - imeTop; placedByHand = true } else freeY = params.y
                            params.x = edgeX(edgeLeft)
                            wm.updateViewLayout(dock, params)
                            prefs().edit()
                                .putBoolean(AppPrefs.KEY_OVERLAY_EDGE_LEFT, edgeLeft)
                                .putInt(AppPrefs.KEY_OVERLAY_Y, freeY)
                                .apply { if (placedByHand) putInt(AppPrefs.KEY_OVERLAY_KEYBOARD_OFFSET, keyboardOffset) }
                                .apply()
                        }
                        3 -> if (state == State.RECORDING) stopRecordingAndFinalize()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun removeOverlays() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        dockView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        stage?.remove()
        stage = null
        dockView = null
    }

    private fun updateDockVisuals() {
        handler.post {
            val busy = state == State.RECORDING || state == State.POLISHING
            moveOrb()
            // The mic itself moved to the camera. While it listens, a red cross in its old place stops it too.
            val stoppable = state == State.RECORDING && hint == null
            setDockAway(!stoppable && (busy || hint != null || stage?.isOut == true), busy && !stoppable && !fingerDown)
            showCross(stoppable)
            when (state) {
                State.IDLE -> {
                    spinner?.visibility = View.GONE
                    micBadge?.visibility = View.GONE
                }
                State.RECORDING -> {
                    spinner?.visibility = View.GONE
                    if (!activePreset.isDefault) {
                        micBadge?.text = activePreset.badge
                        micBadge?.visibility = View.VISIBLE
                    } else {
                        micBadge?.visibility = View.GONE
                    }
                }
                State.POLISHING -> {
                    spinner?.visibility = if (stage?.isOut == true) View.GONE else View.VISIBLE
                    if (!activePreset.isDefault) {
                        micBadge?.text = activePreset.badge
                        micBadge?.visibility = View.VISIBLE
                    } else {
                        micBadge?.visibility = View.GONE
                    }
                }
                State.ERROR_RETRY -> {
                    spinner?.visibility = View.GONE
                    micBadge?.visibility = View.GONE
                }
            }
        }
    }

    /** Shows the pill for a dictation that runs in our keyboard. A tap on it calls [stop]. Main thread only. */
    fun lendPill(owner: Any, meter: SoundMeter?, stop: () -> Unit) {
        val stage = stage ?: return
        if (state != State.IDLE) return
        closeHint()
        guest = Guest(owner, stop)
        val (x, y) = keyboardMic()
        if (!stage.isStaying) stage.goOut(x, y, guestDisc)
        stage.meter = meter
    }

    fun lentPillThinks(owner: Any) {
        if (guest?.owner === owner) stage?.think()
    }

    fun returnPill(owner: Any) {
        if (guest?.owner !== owner) return
        guest = null
        val (x, y) = keyboardMic()
        stage?.goBack(x, y, guestDisc) { updateDockVisuals() }
    }

    private val guestDisc get() = (30 * dp).toInt()

    /** The keyboard's own mic, at its top right, or above the screen when no keyboard is open. */
    private fun keyboardMic(): Pair<Int, Int> =
        if (imeTop > 0) screenW - (28 * dp).toInt() to imeTop + (22 * dp).toInt() else screenW / 2 to -guestDisc

    private fun showCross(on: Boolean) {
        val button = micButton ?: return
        if (on == crossShown) return
        crossShown = on
        val pad = if (on) 0 else (PAD_DP * dp).toInt()
        button.setPadding(pad, pad, pad, pad)
        button.background = if (on) Look.mic(intArrayOf(COLOR_RECORDING)) else Look.mic()
        button.imageTintList = if (on) null else ColorStateList.valueOf(Look.INK)
        if (on) button.setImageDrawable(Look.IconDrawable(Look.Icon.CLOSE, COLOR_RECORDING)) else button.setImageResource(R.drawable.ic_mic)
        button.contentDescription = if (on) "Stop and keep the words" else "Talk"
        if (on) popIn(button)
    }

    private fun setDockAway(away: Boolean, untouchable: Boolean) {
        val dock = dockView ?: return
        val params = dockParams ?: return
        dock.getChildAt(0).alpha = if (away) 0f else 1f
        // A finger that is holding to talk still has to be felt when it lifts.
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (untouchable) params.flags or flag else params.flags and flag.inv()
        if (flags == params.flags) return
        params.flags = flags
        (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(dock, params)
    }

    /** Sends the live mic to the corner when listening starts, and home again when the words are done. */
    private fun moveOrb() {
        if (guest != null) return
        val stage = stage ?: return
        val button = micButton ?: return
        val size = (BTN_DP * dp).toInt()
        val disc = (size * Look.MicDrawable.DISC).toInt()
        val at = IntArray(2).also(button::getLocationOnScreen)
        // With no bubble showing, the mic comes from the top edge, where the Quick Settings button was.
        val hidden = dockView?.visibility != View.VISIBLE
        val x = if (hidden) screenW / 2 else at[0] + size / 2
        val y = if (hidden) -size else at[1] + size / 2
        when (state) {
            State.RECORDING -> if (!stage.isStaying) {
                stage.goOut(x, y, disc)
            }
            State.POLISHING -> stage.think()
            State.IDLE, State.ERROR_RETRY -> hint?.let {
                if (!stage.isStaying) stage.goOut(x, y, disc)
                stage.hint(it.left, it.right)
            } ?: stage.goBack(x, y, disc) {
                if (state == State.IDLE || state == State.ERROR_RETRY) {
                    setDockAway(away = false, untouchable = false)
                    popIn(button)
                }
            }
        }
    }

    private fun popIn(view: View) {
        view.animate().cancel()
        view.scaleX = 0.8f
        view.scaleY = 0.8f
        view.animate().scaleX(1f).scaleY(1f).setDuration(180).start()
    }

    // --- State Machine ---

    private fun onMicTap() {
        when (state) {
            State.IDLE -> startRecording(ShortcutStore.defaultPreset(prefs()))
            State.RECORDING -> stopRecordingAndFinalize()
            State.POLISHING -> onCancelClicked()
            State.ERROR_RETRY -> onRetryFailedClip()
        }
    }

    private fun onCancelClicked() {
        if (state == State.IDLE) return
        val raw = pendingRaw
        if (raw != null && activeCleanupCall != null) {
            // Cancelling during cleanup keeps the words exactly as spoken.
            sessionGen.incrementAndGet()
            activeCleanupCall?.cancel()
            activeCleanupCall = null
            finishAndInject(raw, badge = activePreset.badge, polished = false)
            return
        }
        cancelActiveSession(silent = false)
    }

    /** Even a dictation that was thrown away stays under Saved recordings for a while, in case that was a slip. */
    private fun keepDiscarded() {
        val recorder = wavRecorder ?: return
        val heard = lastLiveDraftText
        if (heard.isBlank() && (voiceFocus?.voicedMs ?: 0) < WORTH_SAVING_MS) return recorder.abortAndDelete()
        val seconds = recorder.durationSeconds()
        try { recorder.finish() } catch (_: Exception) { return }
        saveClipRecord(recorder.wavFile.absolutePath, seconds, activePreset, heard, heard.ifBlank { null }, RecordingStore.STATUS_COMPLETED)
    }

    private fun cancelActiveSession(silent: Boolean, keepWords: Boolean = false) {
        polish?.let { settle(it, it.quick) }
        sessionGen.incrementAndGet()
        recordingActive.set(false)
        handler.removeCallbacks(timerTicker)

        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null

        liveSession?.cancel()
        liveSession = null

        activeRestCall?.cancel()
        activeRestCall = null
        activeCleanupCall?.cancel()
        activeCleanupCall = null
        pendingRaw = null

        keepDiscarded()
        wavRecorder = null

        if (keepWords) {
            handler.removeCallbacks(typeLive)
            liveWords = ""
            liveTyper = null
        } else clearLiveWords()
        failedClip = null
        latestCommittedText = ""
        latestInterimText = ""
        state = State.IDLE
        updateDockVisuals()
        scheduleDockRefresh()
    }

    private fun startRecording(preset: ShortcutPreset) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            refuse("The microphone isn't allowed yet", SetupActivity.Step.MICROPHONE)
            return
        }

        val limited = !AppPrefs.isOnPhone(prefs()) && PhoneBackup.shouldUseNow(this)
        if (limited) Diag.log(this, "Google's free limit is used up for now, so the phone is writing")
        val useLocal = limited || AppPrefs.isOnPhone(prefs())
        onPhone = useLocal
        val useElevenLabs = AppPrefs.isElevenLabs(prefs())
        val sttKey = AppPrefs.activeSttApiKey(prefs())
        if (useLocal) PhoneBackup.keepReady(this)
        if (useLocal && !PhoneBackup.canStart(this)) {
            Diag.log(this, "refused: no speech model yet")
            showHint(PhoneBackup.NOT_YET.short, "Tap to get it", action = ::offerSpeech)
            return
        }

        // Asking another app about its text box takes a while, so this asks once.
        val focused = findFocusedEditableNode()
        if (!isDictationAllowedHere(focused)) {
            refuse("Dictation is off for this box")
            return
        }

        closeHint()
        guest?.let { guest = null; it.stop() }
        polish?.let { settle(it, it.quick) }
        val gen = sessionGen.incrementAndGet()
        targetPackage = focused?.packageName?.toString() ?: activeAppPackage()
        Diag.log(this, "start in $targetPackage, keyboard ${if (imeTop > 0) "up" else "not up"}")
        timings = Timings()
        nextLiveWrite = 0L
        audioPeak = 0
        voiceFocus = null
        partialCount = 0
        liveWords = ""
        endFixWatch()
        liveTyper = if (DictationPrefs.liveTyping(prefs())) {
            focused?.takeIf { it.isEditable && !it.isPassword }?.let { box ->
                val app = box.packageName
                LiveTyper(NodeTextBox(box) {
                    findFocusedEditableNode()?.takeIf { it.isEditable && !it.isPassword && it.packageName == app }
                })
            }
        } else null
        lastInserted = null
        activePreset = preset
        activeClipId = RecordingStore.newClipId()
        streamFailedDuringRecording = false
        wordsBeforeDrop = ""
        streamQuotaExceeded = false
        latestCommittedText = ""
        latestInterimText = ""
        lastLiveDraftText = ""
        failedClip = null

        // The message so far and the last few dictations here help with unclear words. The chat itself only
        // goes along when the person has turned that on.
        activeContext = if (preset.postProcess && !useLocal) {
            ScreenContextCapture.capture(this, focused, RecentWords.of(targetPackage), DictationPrefs.readChat(prefs()))
                .takeUnless { it.screenText.isBlank() && it.textBeforeCursor.isBlank() && it.recentDictations.isEmpty() }
        } else null

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, CHUNK_BYTES * 16)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
            )
        } catch (_: SecurityException) {
            refuse("The microphone isn't allowed yet", SetupActivity.Step.MICROPHONE)
            return
        } catch (e: IllegalArgumentException) {
            refuse("The microphone wouldn't open")
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            refuse("The microphone wouldn't open. Another app may be using it.")
            return
        }

        val wavFile = RecordingStore.createWavFile(this, activeClipId)
        val diskRecorder = try {
            PcmWavFileRecorder(wavFile, SAMPLE_RATE)
        } catch (e: Exception) {
            recorder.release()
            refuse("Couldn't save the recording. Your phone may be out of space.")
            return
        }

        // Points the phone's microphones at the person holding it, on phones that can.
        val aimed = DictationPrefs.focusVoice(prefs()) && try {
            recorder.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER)
        } catch (_: RuntimeException) { false }
        if (aimed) Diag.log(this, "microphones aimed at the speaker")
        audioRecord = recorder
        wavRecorder = diskRecorder
        recordingStartMs = System.currentTimeMillis()
        recordingActive.set(true)
        state = State.RECORDING

        updateDockVisuals()
        handler.removeCallbacks(timerTicker)
        handler.postDelayed(timerTicker, DictationPrefs.maxSeconds(prefs()) * 1000L)

        // Live words, from Google or from the phone itself.
        run {
            var reconnects = 0
            lateinit var connect: () -> LiveStreamSession?
            val streamListener = object : StreamListener {
                override fun onReady() = timings.mark(Timings.Step.READY)

                override fun onTranscriptUpdate(committed: String, interim: String) {
                    if (gen != sessionGen.get()) return
                    timings.words()
                    reconnects = 0
                    latestCommittedText = committed
                    latestInterimText = interim
                    val draft = listOf(wordsBeforeDrop, committed.trim(), interim.trim())
                        .filter { it.isNotEmpty() }.joinToString(" ")
                    if (draft.isNotEmpty()) {
                        lastLiveDraftText = Heard.whole(draft, lastLiveDraftText)
                        handler.post { if (gen == sessionGen.get()) onLiveWords(draft) }
                    }
                }

                override fun onFinalized(fullText: String) {
                    if (gen != sessionGen.get()) return
                    val complete = (liveSession as? GeminiLiveClient.LiveSession)?.isComplete ?: true
                    handler.post {
                        if (gen != sessionGen.get()) return@post
                        val finalRaw = "$wordsBeforeDrop $fullText".trim()
                        // Speech services sometimes make up a word out of a bump or a hum.
                        if ((voiceFocus?.voicedMs ?: 0) < VoiceFocus.MIN_SPEECH_MS && Heard.wordsOf(finalRaw).size <= MADE_UP_WORDS &&
                            Heard.wordsOf(lastLiveDraftText).size <= MADE_UP_WORDS) {
                            lastLiveDraftText = ""
                            wavRecorder?.abortAndDelete()
                            resetToIdle("I didn't hear any words. Try again a little closer.")
                        } else if (finalRaw.isEmpty() && lastLiveDraftText.isBlank() && (voiceFocus?.voicedMs ?: 0) < WORTH_ASKING_MS) {
                            wavRecorder?.abortAndDelete()
                            resetToIdle("nothing heard in a short sound")
                        } else if (finalRaw.isEmpty()) {
                            val wavPath = wavRecorder?.wavFile?.absolutePath
                            if (onPhone && wavPath != null) transcribeOnPhone(gen, File(wavPath), preset)
                            else if (wavPath != null && File(wavPath).length() > 1000) {
                                transcribeSavedWavFallback(gen, wavPath, preset, "")
                            } else {
                                resetToIdle("I didn't hear any words. Try again a little louder.")
                            }
                        } else {
                            latestCommittedText = finalRaw
                            latestInterimText = ""
                            val short = Repair.looksShort(finalRaw, voiceFocus?.voicedMs ?: 0)
                            if (!complete || short) Diag.log(this@WhisperAccessibilityService, "final text ${if (short) "looks short" else "never came whole"}")
                            onStage1Complete(gen, finalRaw, preset, wavRecorder?.wavFile?.absolutePath, sure = complete && !short && !streamFailedDuringRecording)
                        }
                    }
                }

                override fun onError(message: String, partialCommitted: String) {
                    if (gen != sessionGen.get()) return
                    Log.w(TAG, "Live stream error: $message")
                    Diag.log(this@WhisperAccessibilityService, "live error: $message")
                    val quota = useElevenLabs && ElevenLabsLiveClient.isQuotaError(message)
                    handler.post {
                        if (gen != sessionGen.get()) return@post
                        if (partialCommitted.isNotBlank()) latestCommittedText = partialCommitted
                        streamFailedDuringRecording = true
                        if (quota) streamQuotaExceeded = true
                        if (state == State.RECORDING) {
                            // Keep the live words coming. The gap is filled from the recording at the end.
                            liveSession = null
                            wordsBeforeDrop = lastLiveDraftText
                            if (!quota && !onPhone && Problem.explain(message).fix != Problem.Fix.KEY && !Problem.isLimit(message) && reconnects++ < MOST_RECONNECTS) {
                                handler.postDelayed({
                                    if (gen == sessionGen.get() && state == State.RECORDING && liveSession == null) liveSession = connect()
                                }, 400L * reconnects)
                            }
                        } else if (state == State.POLISHING && onPhone) {
                            wavRecorder?.wavFile?.let { transcribeOnPhone(gen, it, preset) }
                        } else if (state == State.POLISHING && !quota && canFillIn()) {
                            onStage1Complete(gen, lastLiveDraftText, preset, wavRecorder?.wavFile?.absolutePath, sure = false)
                        } else if (state == State.POLISHING) {
                            val wavPath = wavRecorder?.wavFile?.absolutePath
                            if (wavPath != null && File(wavPath).exists()) {
                                if (quota) {
                                    handleOutOfCreditsFallback(gen, wavPath, preset, latestCommittedText, message)
                                } else {
                                    // The recording is still whole, so try it once before giving up.
                                    transcribeSavedWavFallback(gen, wavPath, preset, latestCommittedText)
                                }
                            } else {
                                resetToIdle(Problem.explain(message).text)
                            }
                        }
                    }
                }
            }
            connect = {
                if (useLocal) {
                    PhoneBackup.listen(this, preset.toBcp47(), streamListener)
                } else if (useElevenLabs) {
                    ElevenLabsLiveClient.startStream(
                        apiKey = sttKey,
                        model = AppPrefs.elevenLabsStreamModel(prefs()),
                        languageCode = preset.languageCode,
                        listener = streamListener
                    )
                } else {
                    GeminiLiveClient.startStream(
                        apiKey = sttKey,
                        model = AppPrefs.streamingModel(prefs()),
                        languageBcp47 = preset.toBcp47(),
                        listener = streamListener,
                        vocabulary = DictationPrefs.words(prefs()).map { it.canonical }
                    )
                }
            }
            liveSession = connect()
            if (!useLocal && preset.postProcess) PostProcessor.warmUp(AppPrefs.cleanupBaseUrl(prefs()))
        }

        thread(name = "pw-audio-capture") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            if (!recordingActive.get() || gen != sessionGen.get()) return@thread
            val tone = StartTone.play(this)
            try {
                recorder.startRecording()
            } catch (e: IllegalStateException) {
                // Also happens when the person let go at once, which is not a fault.
                Diag.log(this, "microphone didn't start: ${e.message}")
                return@thread
            }
            val focus = VoiceFocus(DictationPrefs.focusVoice(prefs()), VoiceFocus.lastVoiceDb)
            voiceFocus = focus
            val meter = SoundMeter()
            stage?.meter = meter
            val buf = ByteArray(CHUNK_BYTES)
            while (recordingActive.get() && gen == sessionGen.get()) {
                val n = try { recorder.read(buf, 0, buf.size) } catch (_: Exception) { -1 }
                if (n > 0) {
                    timings.mark(Timings.Step.MIC)
                    audioPeak = maxOf(audioPeak, SelfCheck.peakOf(buf, n))
                    val quiet = tone.over
                    if (quiet) focus.process(buf, n)
                    diskRecorder.write(buf, 0, n)
                    if (quiet) meter.feed(buf, n)
                    liveSession?.sendPcm(buf, n)
                } else if (n < 0) {
                    break
                }
            }
        }
    }

    private fun stopRecordingAndFinalize() {
        val gen = sessionGen.get()
        timings.mark(Timings.Step.STOP)
        // Shown before anything else, so the tap is answered at once.
        stage?.think()
        Diag.log(this, "bars: ${stage?.frames}")
        recordingActive.set(false)
        handler.removeCallbacks(timerTicker)

        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null

        val diskRec = wavRecorder
        val bytesWritten = try { diskRec?.finish() ?: 0L } catch (_: Exception) { 0L }
        val wavFile = diskRec?.wavFile
        Diag.log(this, "stop after $bytesWritten bytes, loudest $audioPeak, $partialCount live updates, " +
            "voice for ${voiceFocus?.voicedMs ?: 0} ms at ${voiceFocus?.voiceDb?.takeIf { !it.isNaN() }?.toInt() ?: "?"} dB")
        voiceFocus?.takeIf { it.voicedMs > 500 }?.let { VoiceFocus.lastVoiceDb = it.voiceDb }

        if (bytesWritten <= 0L || wavFile == null || !wavFile.exists()) {
            diskRec?.abortAndDelete()
            wavRecorder = null
            liveSession?.cancel()
            liveSession = null
            resetToIdle("That was too short. Keep holding while you talk.")
            return
        }
        if (audioPeak == 0 && lastLiveDraftText.isBlank()) {
            diskRec.abortAndDelete()
            liveSession?.cancel()
            resetToIdle("Your phone sent only silence. Another app may be using the microphone.")
            // A long silence means someone was talking into a blocked microphone, not a bump.
            if (bytesWritten > 3 * SAMPLE_RATE * 2) showHint("Mic is busy", "Try again")
            return
        }
        if (nobodySpoke()) {
            diskRec.abortAndDelete()
            liveSession?.cancel()
            liveSession = null
            resetToIdle("nothing was said")
            return
        }

        state = State.POLISHING
        updateDockVisuals()

        if (onPhone && liveSession == null) {
            transcribeOnPhone(gen, wavFile, activePreset)
            return
        }

        if (streamQuotaExceeded) {
            liveSession?.cancel()
            liveSession = null
            handleOutOfCreditsFallback(gen, wavFile.absolutePath, activePreset, latestCommittedText, "Out of credits")
        } else if (liveSession == null) {
            liveSession?.cancel()
            liveSession = null
            // With words in the box, those are the result for now, and the recording fills in the rest.
            if (canFillIn()) onStage1Complete(gen, lastLiveDraftText, activePreset, wavFile.absolutePath, sure = false)
            else transcribeSavedWavFallback(gen, wavFile.absolutePath, activePreset, latestCommittedText)
        } else {
            liveSession?.finish()
        }
    }

    private fun transcribeOnPhone(gen: Long, wavFile: File, preset: ShortcutPreset) {
        onPhone = true
        if (!PhoneBackup.isReady(this)) return waitForSpeech(gen, wavFile, preset)
        transcribeLocalFromWav(gen, wavFile, preset)
    }

    /** The speech model is still on its way. The recording waits for it, and the words come by themselves. */
    private fun waitForSpeech(gen: Long, wavFile: File, preset: ShortcutPreset) {
        if (canFillIn()) return onStage1Complete(gen, lastLiveDraftText, preset, wavFile.absolutePath, sure = false)
        enterOfflineRetryState(wavFile.absolutePath, preset, "", Problem.SPEECH_NOT_READY)
    }

    private fun offerSpeech() = startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra(PhoneBackup.EXTRA_OFFER, true))

    /** Google couldn't do it. Lets the phone finish the job if it can, else explains and keeps the recording. */
    private fun googleFailed(gen: Long, wavPath: String, preset: ShortcutPreset, partial: String, error: String) {
        if (Problem.isLimit(error)) PhoneBackup.googleHitLimit()
        val wavFile = File(wavPath)
        if (Problem.explain(error).fix != Problem.Fix.BACKUP || !PhoneBackup.isReady(this) || !wavFile.exists()) {
            enterOfflineRetryState(wavPath, preset, partial, error)
            return
        }
        Diag.log(this, "using the phone instead: $error")
        transcribeOnPhone(gen, wavFile, preset)
    }

    private fun transcribeLocalFromWav(
        gen: Long,
        wavFile: File,
        preset: ShortcutPreset
    ) {
        thread(name = "pw-local-decode") {
            try {
                val allBytes = wavFile.readBytes()
                if (allBytes.size <= 44) {
                    handler.post { if (gen == sessionGen.get()) resetToIdle("No audio captured") }
                    return@thread
                }
                val pcmLen = allBytes.size - 44
                val samples = FloatArray(pcmLen / 2)
                for (i in samples.indices) {
                    val idx = 44 + i * 2
                    val lo = allBytes[idx].toInt() and 0xFF
                    val hi = allBytes[idx + 1].toInt()
                    samples[i] = ((hi shl 8) or lo).toShort().toFloat() / 32768f
                }
                val text = PhoneBackup.transcribe(this, samples)
                handler.post {
                    if (gen != sessionGen.get()) return@post
                    if (text == null) {
                        enterOfflineRetryState(wavFile.absolutePath, preset, "", "on-phone model didn't load")
                    } else if (text.isBlank() && lastLiveDraftText.isNotBlank()) {
                        onStage1Complete(gen, lastLiveDraftText, preset, wavFile.absolutePath)
                    } else if (text.isBlank()) {
                        resetToIdle("I didn't hear any words. Try again a little louder.")
                    } else {
                        onStage1Complete(gen, text.trim(), preset, wavFile.absolutePath)
                    }
                }
            } catch (e: Throwable) { // also a phone that runs out of memory
                Log.e(TAG, "Local transcription failed", e)
                handler.post {
                    if (gen != sessionGen.get()) return@post
                    enterOfflineRetryState(wavFile.absolutePath, preset, "", "on-phone error: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun transcribeSavedWavFallback(
        gen: Long,
        wavPath: String,
        preset: ShortcutPreset,
        partialSoFar: String
    ) {
        val useElevenLabs = AppPrefs.isElevenLabs(prefs())
        val apiKey = AppPrefs.activeSttApiKey(prefs())
        if (AppPrefs.isOnPhone(prefs()) && File(wavPath).exists()) return transcribeOnPhone(gen, File(wavPath), preset)
        if (apiKey.isBlank()) {
            val missing = if (useElevenLabs) "ElevenLabs API key missing" else "Gemini API key missing"
            enterOfflineRetryState(wavPath, preset, partialSoFar, missing)
            return
        }
        val wavFile = File(wavPath)
        if (!wavFile.exists()) {
            resetToIdle("Saved audio missing")
            return
        }


        thread(name = "pw-wav-retry") {
            val bytes = try { wavFile.readBytes() } catch (e: Exception) {
                handler.post {
                    if (gen == sessionGen.get()) enterOfflineRetryState(wavPath, preset, partialSoFar, "Read failed")
                }
                return@thread
            }
            if (gen != sessionGen.get()) return@thread
            val cb: (RestResult) -> Unit = { res ->
                handler.post {
                    if (gen != sessionGen.get()) return@post
                    activeRestCall = null
                    val raw = res.text?.trim().orEmpty()
                    if (raw.isNotEmpty()) {
                        onStage1Complete(gen, raw, preset, wavPath)
                    } else if (useElevenLabs && ElevenLabsLiveClient.isQuotaError(res.error)) {
                        handleOutOfCreditsFallback(gen, wavPath, preset, partialSoFar, res.error ?: "Out of credits")
                    } else {
                        googleFailed(gen, wavPath, preset, partialSoFar, res.error ?: "Connection timeout")
                    }
                }
            }
            activeRestCall = if (useElevenLabs) {
                ElevenLabsLiveClient.transcribeWav(
                    wavBytes = bytes,
                    apiKey = apiKey,
                    model = AppPrefs.elevenLabsRetryModel(prefs()),
                    languageCode = preset.languageCode,
                    callback = cb
                )
            } else {
                GeminiLiveClient.transcribeWav(
                    wavBytes = bytes,
                    apiKey = apiKey,
                    model = AppPrefs.retryModel(prefs()),
                    languageCode = preset.languageCode,
                    callback = cb
                )
            }
        }
    }

    /** True when live words are in the box and can be completed there later. */
    private fun canFillIn() = lastLiveDraftText.isNotBlank() && liveTyper?.isTyping == true

    /** With [sure] false the text may be missing words, so the recording is sent again to fill them in. */
    private fun onStage1Complete(gen: Long, result: String, preset: ShortcutPreset, wavPath: String?, sure: Boolean = true) {
        // Whatever the last step came back with, words that were already on screen don't disappear.
        val rawText = Heard.whole(result, lastLiveDraftText)
        if (rawText != result.trim()) Diag.log(this, "result had ${Heard.wordsOf(result).size} words, " +
            "live had ${Heard.wordsOf(lastLiveDraftText).size}, kept ${Heard.wordsOf(rawText).size}")
        if (!sure && wavPath != null) {
            if (canFillIn()) return fillInLater(rawText, preset, wavPath)
            if (gen == sessionGen.get() && !onPhone) {
                // Nothing is in the box yet, so it is worth waiting for the whole text. A failure comes back here as sure.
                transcribeSavedWavFallback(gen, wavPath, preset, rawText)
                return
            }
        }
        liveSession = null
        timings.mark(Timings.Step.WORDS)
        val durationSec = wavRecorder?.durationSeconds()
            ?: ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(1)

        if (!preset.postProcess) {
            saveClipRecord(wavPath, durationSec, preset, rawText, rawText, RecordingStore.STATUS_COMPLETED)
            finishAndInject(rawText, badge = preset.badge, polished = false)
            return
        }

        val words = DictationPrefs.words(prefs())
        val style = DictationPrefs.style(prefs())
        val offlineText = Cleanup.offline(rawText, words, punctuate = onPhone, style = style)
        val cleanupKey = AppPrefs.effectiveCleanupApiKey(prefs())
        // On-phone mode keeps everything on the phone, cleanup included.
        if (cleanupKey.isBlank() || onPhone ||
            activeContext?.isEmpty() != false && Cleanup.isAlreadyClean(rawText, offlineText, style, preset.languageCode)) {
            saveClipRecord(wavPath, durationSec, preset, rawText, offlineText, RecordingStore.STATUS_COMPLETED)
            finishAndInject(offlineText,
                badge = preset.badge, polished = true)
            return
        }
        // The quick tidy-up goes in the box at once, and that is the end of it for the person. Google's version
        // takes its place quietly if it comes soon.
        handler.removeCallbacks(typeLive)
        liveWords = ""
        val typer = liveTyper
        val inBox = typer?.finish(offlineText)
        if (inBox == LiveTyper.Result.BOX_CHANGED) {
            saveClipRecord(wavPath, durationSec, preset, rawText, offlineText, RecordingStore.STATUS_COMPLETED)
            finishAndInject(offlineText, badge = preset.badge, polished = true)
            return
        }
        if (typer != null && inBox == LiveTyper.Result.DONE) {
            liveTyper = null
            lastInserted = offlineText.trim()
            saveClipRecord(wavPath, durationSec, preset, rawText, offlineText, RecordingStore.STATUS_COMPLETED)
            wavRecorder = null
            failedClip = null
            state = State.IDLE
            updateDockVisuals()
            scheduleDockRefresh()
            timings.mark(Timings.Step.DONE)
            Diag.log(this, timings.summary())
            val job = Polish(offlineText, SystemClock.elapsedRealtime()).also { polish = it }
            job.call = cleanUp(rawText, words, style, cleanupKey, preset) { result ->
                if (polish !== job) return@cleanUp
                val better = result.text?.takeIf { it.isNotBlank() }
                val used = better != null && typer.polish(better)
                Diag.log(this, "polish after ${SystemClock.elapsedRealtime() - job.begun} ms: " +
                    (if (used) "used" else result.error ?: "the box changed, left alone"))
                if (used) {
                    lastInserted = better!!.trim()
                    saveClipRecord(wavPath, durationSec, preset, rawText, better, RecordingStore.STATUS_COMPLETED)
                }
                settle(job, if (used) better!! else offlineText, watch = true)
            }
            handler.postDelayed({
                if (polish === job) {
                    Diag.log(this, "polish took too long")
                    settle(job, offlineText, watch = true)
                }
            }, POLISH_WAIT_MS)
            return
        }

        pendingRaw = rawText
        timings.cleanedByGoogle()
        val giveUp = Runnable {
            if (gen != sessionGen.get() || state != State.POLISHING) return@Runnable
            Diag.log(this, "cleanup took too long, used phone rules")
            sessionGen.incrementAndGet()
            activeCleanupCall?.cancel()
            activeCleanupCall = null
            saveClipRecord(wavPath, durationSec, preset, rawText, offlineText, RecordingStore.STATUS_COMPLETED)
            finishAndInject(offlineText, badge = preset.badge, polished = true)
        }
        handler.postDelayed(giveUp, CLEANUP_WAIT_MS)
        activeCleanupCall = cleanUp(rawText, words, style, cleanupKey, preset) { result ->
            if (gen != sessionGen.get()) return@cleanUp
            handler.removeCallbacks(giveUp)
            activeCleanupCall = null
            val better = result.text?.takeIf { it.isNotBlank() }
            if (better == null) Diag.log(this, "cleanup used phone rules: ${result.error}")
            val text = better ?: offlineText
            saveClipRecord(wavPath, durationSec, preset, rawText, text, RecordingStore.STATUS_COMPLETED)
            finishAndInject(text, badge = preset.badge, polished = text != rawText)
        }
    }

    /** Asks Google to tidy up the words. [then] runs on the main thread. */
    private fun cleanUp(raw: String, words: List<VocabEntry>, style: String, key: String, preset: ShortcutPreset,
                        context: ScreenContext? = activeContext,
                        then: (PostProcessor.Result) -> Unit) = PostProcessor.process(
        rawText = raw,
        prompt = Cleanup.prompt(AppPrefs.cleanupPrompt(prefs()), words, style),
        apiKey = key,
        baseUrl = AppPrefs.cleanupBaseUrl(prefs()),
        model = AppPrefs.cleanupModel(prefs()),
        context = context,
        languageCode = preset.languageCode,
        names = words.map { it.canonical }
    ) { result -> handler.post { then(result.copy(text = result.text?.let { Cleanup.lively(it, style) })) } }

    /** Finished words that are already in the box, while a better version may still come. */
    /** Dictations that are being completed in the background, by recording. */
    private val repairs = mutableMapOf<String, Repair>()

    /** Ends the dictation with the words there are, and completes them in the box as soon as that is possible. */
    private fun fillInLater(raw: String, preset: ShortcutPreset, wavPath: String) {
        val typer = liveTyper ?: return
        liveSession?.cancel()
        liveSession = null
        timings.mark(Timings.Step.WORDS)
        saveClipRecord(wavPath, wavRecorder?.durationSeconds() ?: 1, preset, raw, null, RecordingStore.STATUS_FAILED)
        finishAndInject(Cleanup.offline(raw, DictationPrefs.words(prefs()), punctuate = onPhone, style = DictationPrefs.style(prefs())), badge = preset.badge, polished = false)
        repair(typer, raw, preset, activeClipId, wavPath)
    }

    private fun repair(typer: LiveTyper, raw: String, preset: ShortcutPreset, clipId: String, wavPath: String) {
        val app = targetPackage
        val words = DictationPrefs.words(prefs())
        repairs.remove(clipId)?.stop()
        repairs[clipId] = Repair(this, preset, raw, { File(wavPath).takeIf { it.exists() }?.readBytes() }) { whole ->
            repairs.remove(clipId)
            if (failedClip?.id == clipId) { closeHint(); leaveFailedClip() }
            var best = Cleanup.offline(whole, words, punctuate = AppPrefs.isOnPhone(prefs()), style = DictationPrefs.style(prefs()))
            fun use() {
                RecordingStore.listClips(this).firstOrNull { it.id == clipId }?.let {
                    RecordingStore.upsertClip(this, it.copy(partialText = whole, finalText = best, status = RecordingStore.STATUS_COMPLETED))
                }
                putBack(typer) { best }
            }
            use()
            val key = AppPrefs.effectiveCleanupApiKey(prefs())
            if (preset.postProcess && key.isNotBlank() && !AppPrefs.isOnPhone(prefs())) cleanUp(whole, words, DictationPrefs.style(prefs()), key, preset, context = null) { result ->
                best = result.text?.takeIf { it.isNotBlank() } ?: return@cleanUp
                RecentWords.add(app, best)
                use()
            }
        }.also { it.start() }
    }

    /** Swaps in the whole text once nobody is dictating or typing in that box. */
    private fun putBack(typer: LiveTyper, tries: Int = 0, text: () -> String) {
        if (tries > MOST_PUT_BACKS) return Diag.log(this, "repair: the box never came to rest")
        typing.execute {
            val seen = typer.now()
            handler.postDelayed({
                val busy = state != State.IDLE
                when {
                    busy -> putBack(typer, tries, text)
                    seen == null -> Diag.log(this, "repair: the box is gone")
                    typer.now() != seen -> putBack(typer, tries + 1, text)
                    else -> {
                        // This is not the person fixing a word.
                        endFixWatch()
                        Diag.log(this, "repair: ${if (typer.restore(text(), seen)) "filled in" else "the box holds something else"}")
                    }
                }
            }, STILL_MS)
        }
    }

    private class Polish(val quick: String, val begun: Long) { var call: Call? = null }
    private var polish: Polish? = null

    private fun settle(job: Polish, text: String, watch: Boolean = false) {
        polish = null
        job.call?.cancel()
        recordHistory(text)
        // Watching any earlier would take the swap for a fix by the person.
        if (watch) watchForFixes(text)
    }

    private fun finishAndInject(
        text: String,
        badge: String,
        polished: Boolean
    ) {
        pendingRaw = null
        recordHistory(text)
        wavRecorder = null
        failedClip = null
        state = State.IDLE
        updateDockVisuals()

        timings.mark(Timings.Step.DONE)
        Diag.log(this, timings.summary())
        injectText(text)
    }

    private fun handleOutOfCreditsFallback(
        gen: Long,
        wavPath: String,
        preset: ShortcutPreset,
        partialSoFar: String,
        errorReason: String
    ) {
        val wavFile = File(wavPath)
        if (!PhoneBackup.isReady(this)) {
            enterOfflineRetryState(
                wavPath, preset, partialSoFar,
                "Out of credits — download a local model or switch provider in Settings"
            )
            return
        }

        // Persist local mode until the user manually re-enables cloud in Settings
        prefs().edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).apply()

        transcribeLocalFromWav(gen, wavFile, preset)
    }

    private fun nobodySpoke() = latestCommittedText.isBlank() && lastLiveDraftText.isBlank() &&
        voiceFocus.let { it != null && it.voicedMs < VoiceFocus.MIN_SPEECH_MS }

    private fun enterOfflineRetryState(
        wavPath: String,
        preset: ShortcutPreset,
        partialText: String,
        errorReason: String
    ) {
        // A bump or a change of mind isn't worth a word, whatever else went wrong.
        if (GeminiLiveClient.heardNothing(errorReason) && lastLiveDraftText.isNotBlank()) {
            onStage1Complete(sessionGen.get(), lastLiveDraftText, preset, wavPath)
            return
        }
        if (GeminiLiveClient.heardNothing(errorReason) || nobodySpoke()) {
            resetToIdle("nothing was said, $errorReason")
            return
        }
        Diag.log(this, "failed: $errorReason")
        val problem = Problem.explain(errorReason)
        // Only a problem that needs the person is worth a word. The rest is put right in the background.
        if (lastLiveDraftText.isNotBlank() && problem.fix != Problem.Fix.KEY) {
            onStage1Complete(sessionGen.get(), lastLiveDraftText, preset, wavPath, sure = !canFillIn())
            return
        }
        val durationSec = wavRecorder?.durationSeconds()
            ?: ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(1)
        val clip = SavedClip(
            id = activeClipId.ifBlank { RecordingStore.newClipId() },
            wavPath = wavPath,
            createdAtMs = System.currentTimeMillis(),
            durationSec = durationSec,
            presetId = preset.id,
            presetBadge = preset.badge,
            languageCode = preset.languageCode,
            partialText = partialText,
            finalText = null,
            status = RecordingStore.STATUS_FAILED,
            liveDraftText = lastLiveDraftText
        )
        RecordingStore.upsertClip(this, clip)
        failedClip = clip
        state = State.ERROR_RETRY
        updateDockVisuals()
        // Meanwhile it keeps trying by itself.
        val typer = liveTyper
        if (typer != null && problem.fix != Problem.Fix.KEY) repair(typer, "", preset, clip.id, wavPath)
        val limit = Problem.isLimit(errorReason)
        val offer = problem.fix == Problem.Fix.BACKUP && (limit || errorReason == Problem.SPEECH_NOT_READY) && !PhoneBackup.downloading && !PhoneBackup.isReady(this)
        // The words would be lost if nothing were said. Left alone, the recording waits under Saved recordings.
        showHint(problem.short, if (problem.fix == Problem.Fix.KEY || offer) "Tap to fix" else "Tap to retry", then = ::leaveFailedClip) {
            when {
                problem.fix == Problem.Fix.KEY -> { leaveFailedClip(); openSetup(SetupActivity.Step.KEY) }
                offer -> { leaveFailedClip(); offerSpeech() }
                else -> onRetryFailedClip()
            }
        }
    }

    private fun leaveFailedClip() {
        if (state != State.ERROR_RETRY) return
        handler.removeCallbacks(typeLive)
        // The live words stay in the box. Where they couldn't be typed, they go in now.
        val unseen = lastLiveDraftText.takeIf { it.isNotBlank() && liveTyper?.isTyping != true }
        liveTyper = null
        failedClip = null
        wavRecorder = null
        state = State.IDLE
        unseen?.let { injectText(Cleanup.offline(it, DictationPrefs.words(prefs()), style = DictationPrefs.style(prefs()))) }
        updateDockVisuals()
        scheduleDockRefresh()
    }

    private class Hint(val left: String, val right: String, val then: () -> Unit, val action: (() -> Unit)?)
    private var hint: Hint? = null
    private val endHint = Runnable { closeHint()?.then?.invoke() }

    /** A few words in the pill itself, only for what the person has to know. A tap runs [action]. */
    private fun showHint(left: String, right: String, then: () -> Unit = {}, action: (() -> Unit)? = null) {
        hint = Hint(left, right, then, action)
        handler.removeCallbacks(endHint)
        handler.postDelayed(endHint, if (action == null) 2500L else 7000L)
        updateDockVisuals()
    }

    private fun closeHint(): Hint? {
        val was = hint ?: return null
        hint = null
        handler.removeCallbacks(endHint)
        updateDockVisuals()
        return was
    }

    private fun onRetryFailedClip() {
        closeHint()
        val clip = failedClip ?: return
        repairs.remove(clip.id)?.stop()
        val gen = sessionGen.incrementAndGet()
        val preset = ShortcutStore.findById(prefs(), clip.presetId)
        activePreset = preset
        activeClipId = clip.id
        state = State.POLISHING
        updateDockVisuals()
        transcribeSavedWavFallback(gen, clip.wavPath, preset, clip.partialText)
    }

    private fun saveClipRecord(
        wavPath: String?,
        durationSec: Int,
        preset: ShortcutPreset,
        partialText: String,
        finalText: String?,
        status: String
    ) {
        if (wavPath.isNullOrBlank()) return
        val clip = SavedClip(
            id = activeClipId.ifBlank { RecordingStore.newClipId() },
            wavPath = wavPath,
            createdAtMs = System.currentTimeMillis(),
            durationSec = durationSec,
            presetId = preset.id,
            presetBadge = preset.badge,
            languageCode = preset.languageCode,
            partialText = partialText,
            finalText = finalText,
            status = status,
            liveDraftText = lastLiveDraftText
        )
        RecordingStore.upsertClip(this, clip)
    }

    private fun recordHistory(text: String) = RecentWords.add(targetPackage, text)

    /** Says why dictation can't start. Shown by the bubble itself because Android hides an app's toasts here. */
    private fun refuse(reason: String, fix: SetupActivity.Step? = null) {
        Diag.log(this, "refused: $reason")
        when {
            fix != null -> showHint(if (fix == SetupActivity.Step.KEY) "No key yet" else "Mic is off", "Tap to fix") { openSetup(fix) }
            reason.startsWith("The microphone") -> showHint("Mic is busy", "Try again")
        }
    }

    private fun openSetup(step: SetupActivity.Step) = startActivity(
        Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_STEP, step.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    )

    /** Closes without a word. The reason goes in the report. */
    private fun resetToIdle(msg: String) {
        Diag.log(this, "ended: $msg")
        if (lastLiveDraftText.isNotBlank()) {
            // Words were heard, so they are the result, whatever went wrong afterwards.
            onStage1Complete(sessionGen.get(), lastLiveDraftText, activePreset, wavRecorder?.wavFile?.absolutePath?.takeIf { File(it).exists() })
            return
        }
        clearLiveWords()
        wavRecorder = null
        liveSession = null
        state = State.IDLE
        updateDockVisuals()
        scheduleDockRefresh()
    }

    // --- Text Injection (Standard Android Editable Fields, Termux removed) ---

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { return it }
        // Touching the bubble can briefly make another window the active one, so look in the app's own window too.
        return windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.isFocused }
            .firstNotNullOfOrNull { it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
    }

    private fun activeAppPackage(): String {
        val app = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .maxByOrNull { (if (it.isFocused) 2 else 0) + (if (it.isActive) 1 else 0) }
        return (app?.root ?: rootInActiveWindow)?.packageName?.toString().orEmpty()
    }

    /** Words heard so far. They go into the box right away, unless the last change was only just made. */
    private fun onLiveWords(words: String) {
        if (partialCount++ == 0) {
            Diag.log(this, "live words started, box ${if (liveTyper == null) "not available" else "ready"}")
        }
        val waiting = liveWords.isNotEmpty()
        liveWords = words
        // While a change is still going in, the next one follows when it is done.
        if (!waiting && nextLiveWrite != Long.MAX_VALUE) handler.postDelayed(typeLive, maxOf(0L, nextLiveWrite - SystemClock.uptimeMillis()))
    }

    private fun typeLiveWords() {
        val words = liveWords
        liveWords = ""
        val typer = liveTyper ?: return
        if (typer.hasStopped || (state != State.RECORDING && state != State.POLISHING)) return
        // Other apps can take a while to accept a change, and waiting for them here would make the bars stutter.
        nextLiveWrite = Long.MAX_VALUE
        typing.execute {
            val begun = SystemClock.uptimeMillis()
            typer.update(words)
            val took = SystemClock.uptimeMillis() - begun
            timings.boxWrite(took)
            handler.post {
                // A slow app gets more time between changes, so it never falls behind.
                nextLiveWrite = begun + took + maxOf(LIVE_TYPING_MS, took)
                if (liveTyper !== typer) return@post
                if (typer.hasStopped) Diag.log(this, "live words stopped, the box holds something else")
                else if (liveWords.isNotEmpty()) {
                    handler.removeCallbacks(typeLive)
                    handler.postDelayed(typeLive, maxOf(0L, nextLiveWrite - SystemClock.uptimeMillis()))
                }
            }
        }
    }

    private fun clearLiveWords() {
        handler.removeCallbacks(typeLive)
        liveWords = ""
        liveTyper?.cancel()
        liveTyper = null
    }

    private fun copy(text: String) = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .setPrimaryClip(ClipData.newPlainText("dictation", text))

    private fun injectText(text: String) {
        handler.removeCallbacks(typeLive)
        val typer = liveTyper
        liveTyper = null
        when (typer?.finish(text)) {
            LiveTyper.Result.DONE -> {
                Diag.log(this, "live words replaced with ${text.length} characters")
                lastInserted = text.trim()
                watchForFixes(text)
                scheduleDockRefresh()
                return
            }
            LiveTyper.Result.BOX_CHANGED -> {
                // Pasting now would repeat words that are already in the box.
                Diag.log(this, "box changed during dictation, copied")
                copy(text)
                scheduleDockRefresh()
                return
            }
            LiveTyper.Result.NOTHING_TYPED, null -> {}
        }
        // Only ever type into the field that has focus, in the app where dictation started.
        val node = findFocusedEditableNode()?.takeIf {
            val pkg = it.packageName?.toString().orEmpty()
            it.isEditable && !it.isPassword && pkg !in DictationPrefs.blockedApps(prefs()) &&
                (targetPackage.isEmpty() || pkg == targetPackage)
        }
        val existing = node?.takeUnless { it.isShowingHintText }?.text
        val insert = Cleanup.withLeadingSpace(existing, node?.textSelectionStart ?: -1, text)
        copy(insert)
        val injected = node != null && tryInjectIntoNode(node, insert)
        lastInserted = insert.takeIf { injected }
        Diag.log(this, "typing ${insert.length} characters: " +
            if (node == null) "no text box, copied" else if (injected) "accepted" else "refused, copied")
        if (injected) {
            confirmPaste(node!!, insert)
            watchForFixes(insert)
        } else {
            // The words went nowhere the person can see, so this one needs saying.
            showHint("Copied", if (node == null) "Paste it" else "Hold to paste")
        }
        scheduleDockRefresh()
        Log.i(TAG, if (injected) "Text injected" else "Clipboard fallback only")
    }

    private var fixWatcher: FixWatcher? = null
    private var startingFixWatch: Runnable? = null
    private val checkFixes = object : Runnable {
        override fun run() {
            if (fixWatcher?.check() == true) handler.postDelayed(this, 1000L) else fixWatcher = null
        }
    }

    /** Looks at the box for a while after dictation, to learn a name the person spells differently. */
    private fun watchForFixes(said: String) {
        endFixWatch()
        if (!Learner.isOn(prefs()) || said.isBlank()) return
        // The box needs a moment to show the finished words.
        val start = startFixWatch(said).also { startingFixWatch = it }
        handler.postDelayed(start, 900L)
    }

    private fun startFixWatch(said: String) = Runnable {
        if (state != State.IDLE || fixWatcher != null) return@Runnable
        val node = findFocusedEditableNode()?.takeIf { it.isEditable && !it.isPassword } ?: return@Runnable
        fixWatcher = FixWatcher({
            if (!node.refresh() || node.isShowingHintText) null else node.text?.toString()
        }, said) { fixes ->
            fixes.forEach { Learner.learn(prefs(), it) }
            Diag.log(this, "learned from ${fixes.size} fixes")
        }
        handler.postDelayed(checkFixes, 1000L)
    }

    private fun endFixWatch() {
        startingFixWatch?.let(handler::removeCallbacks)
        handler.removeCallbacks(checkFixes)
        fixWatcher?.finish()
        fixWatcher = null
    }

    /** Some apps accept a paste and then ignore it. If the box hasn't changed shortly after, set the text directly. */
    private fun confirmPaste(node: AccessibilityNodeInfo, insert: String) {
        val before = node.text?.toString()
        val wasEmpty = node.isShowingHintText || before == ""
        // Without the box's current text there is no safe way to set it, because that could erase something.
        if (before == null && !wasEmpty) return
        handler.postDelayed({
            if (!node.refresh() || !node.isFocused || node.text?.toString() != before) return@postDelayed
            val current = if (wasEmpty) "" else before.orEmpty()
            val at = node.textSelectionStart.takeIf { it in 0..current.length } ?: current.length
            val end = node.textSelectionEnd.takeIf { it in at..current.length } ?: at
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    if (wasEmpty) insert else current.replaceRange(at, end, insert))
            }
            val fixed = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            Diag.log(this, "paste was ignored, setting text ${if (fixed) "worked" else "failed"}")
            if (!fixed) {
                lastInserted = null
                showHint("Copied", "Hold to paste")
            }
        }, 450L)
    }

    private fun tryInjectIntoNode(node: AccessibilityNodeInfo, text: String): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return true

        if (node.isEditable || node.className?.toString()?.contains("EditText") == true) {
            val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
            val start = if (node.textSelectionStart >= 0) node.textSelectionStart else current.length
            val end = if (node.textSelectionEnd >= 0) node.textSelectionEnd else start
            val lo = minOf(start, end)
            val hi = maxOf(start, end)
            val updated = current.replaceRange(lo, hi, text)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            }
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        }
        return false
    }

    // --- Helpers ---

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else (28 * dp).toInt()
    }

    private fun prefs() = getSharedPreferences(AppPrefs.PREFS_NAME, MODE_PRIVATE)
}
