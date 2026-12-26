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
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
import okhttp3.Call
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs

class WhisperAccessibilityService : AccessibilityService() {

    companion object {
        var instance: WhisperAccessibilityService? = null
        private const val TAG = "PhoneWhisper"
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_BYTES = 2048 // 64 ms of 16 kHz mono 16-bit PCM

        private const val BTN_DP = 50
        private const val PAD_DP = 14
        private const val RING_DP = 50
        private const val MARGIN_DP = 6
        private const val DRAG_THRESHOLD_DP = 24
        /** Gboard's toolbar is about as tall as the bubble, so this centres one on the other. */
        private const val TOOLBAR_OFFSET_DP = 1
        /** Marks the panel while it fades away, so news arriving meanwhile brings it back. */
        private const val LEAVING = "leaving"
        /** The shortest time between two changes to the message box. */
        private const val LIVE_TYPING_MS = 80L
        private const val MIN_KEYBOARD_DP = 90
        private const val UPDATE_TICK_MS = 60_000L
        private const val IDLE_ALPHA = 0.6f
        private const val LONG_PRESS_MS = 280L

        private const val COLOR_RECORDING = Look.DANGER
        private const val COLOR_ERROR = Look.DANGER
        private const val COLOR_PRIMARY = Look.ACCENT
        private const val COLOR_PRIMARY_LIGHT = Look.ACCENT
        private const val COLOR_RING = Look.INK
        private const val COLOR_BAR_BG = Look.CARD
        private const val COLOR_BAR_STROKE = Look.LINE
        private const val COLOR_TEXT_PRIMARY = Look.INK
        private const val COLOR_TEXT_PARTIAL = Look.MUTED
        private const val COLOR_TEXT_MUTED = Look.MUTED
        private const val COLOR_DOT_OFFLINE = Look.WARNING
        private const val COLOR_DOT_ERROR = Look.DANGER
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

    private var liveBarView: LinearLayout? = null
    private var liveBarParams: WindowManager.LayoutParams? = null
    private var liveDot: View? = null
    private var liveStatusText: TextView? = null
    private var livePresetChip: TextView? = null
    private var liveModeText: TextView? = null
    private var liveTimerText: TextView? = null
    private var liveTranscriptScroll: ScrollView? = null
    private var liveTranscriptText: TextView? = null
    private var liveActionsRow: LinearLayout? = null
    private var usePartialBtn: TextView? = null
    private var fixKeyBtn: TextView? = null
    private var panelFix = Problem.Fix.NONE
    private var retryBtn: TextView? = null
    private var stage: OrbStage? = null
    private var fingerDown = false

    private var feedbackView: LinearLayout? = null
    private var feedbackParams: WindowManager.LayoutParams? = null
    private var feedbackText: TextView? = null
    private var feedbackUndoBtn: TextView? = null
    private var feedbackFlagBtn: TextView? = null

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
    private var streamQuotaExceeded = false
    private var liveTyper: LiveTyper? = null
    private var timings = Timings()
    private var nextLiveWrite = 0L
    /** True when this dictation stays on the phone, by choice or because Google can't be used. */
    private var onPhone = false
    private var phoneNote: String? = null
    private var liveWords = ""
    private var partialCount = 0
    private val typeLive = Runnable { typeLiveWords() }
    private var latestCommittedText = ""
    private var latestInterimText = ""
    private var lastLiveDraftText = ""
    private var failedClip: SavedClip? = null
    private var lastRawForUndo: String? = null
    private var lastSavedClipId: String? = null
    private var recordingStartMs = 0L
    private var targetPackage = ""
    private var pendingRaw: String? = null
    private var lastInserted: String? = null
    private var imeTop = 0
    /** Where the bubble rests with no keyboard up, and how far from the keyboard's top edge when one is. */
    private var freeY = 0
    private var keyboardOffset = 0
    private var edgeLeft = false
    @Volatile private var audioPeak = 0
    @Volatile private var voiceFocus: VoiceFocus? = null
    private var updateOffered = false
    private var feedbackAction: (() -> Unit)? = null

    private val refreshDock = Runnable { updateDockForKeyboard() }
    private val recheckDock = Runnable { updateDockForKeyboard() }

    /** Keeps the app up to date without anyone noticing. Costs next to nothing, and pauses while the phone sleeps. */
    private val updateTicker = object : Runnable {
        override fun run() {
            Updater.checkIfDue(this@WhisperAccessibilityService)
            installWhenQuiet()
            handler.postDelayed(this, UPDATE_TICK_MS)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            installWhenQuiet()
        }
    }

    /** An update restarts this app, so it waits until nobody is typing, dictating or looking at it. */
    private fun installWhenQuiet() {
        val typing = keyboardWindow() != null
        if (state != State.IDLE || typing || feedbackView?.visibility == View.VISIBLE || PhoneBackup.downloading) return
        Updater.installQuietly(this)
    }

    // Local transcription engine (lazy)
    private var localTranscriber: LocalTranscriber? = null

    private val handler = Handler(Looper.getMainLooper())
    private val timerTicker = object : Runnable {
        override fun run() {
            if (state == State.RECORDING) {
                val sec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(0)
                liveTimerText?.text = formatDuration(sec)
                if (sec >= DictationPrefs.maxSeconds(prefs())) {
                    stopRecordingAndFinalize()
                    return
                }
                handler.postDelayed(this, 500L)
            }
        }
    }
    private val hideFeedback = Runnable {
        feedbackView?.animate()?.alpha(0f)?.setDuration(180)?.withEndAction {
            feedbackView?.visibility = View.GONE
            setFeedbackTouchable(false)
        }?.start()
    }

    private val dp get() = resources.displayMetrics.density
    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels

    override fun onServiceConnected() {
        instance = this
        Diag.log(this, "bubble started, version ${BuildConfig.VERSION_NAME}")
        showOverlays()
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        scheduleDockRefresh()
        if (prefs().getBoolean(AppPrefs.KEY_USE_LOCAL, false)) thread { initLocalModel() }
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
        if (locked || !isDictationAllowedHere() || (ime == null && !DictationPrefs.alwaysShow(prefs()))) {
            dock.visibility = View.GONE
            return
        }
        val bounds = Rect().also { ime?.getBoundsInScreen(it) }
        // A floating or full-screen keyboard reports bounds that say nothing useful about where it sits.
        imeTop = if (ime != null && bounds.top > screenH / 4) bounds.top else 0
        dock.alpha = if (ime == null) IDLE_ALPHA else 1f
        placeDock()
        if (dock.visibility != View.VISIBLE) {
            dock.visibility = View.VISIBLE
            dockView?.getChildAt(0)?.let(::popIn)
            Updater.checkIfDue(this)
        }
        // The usual notice can't show when notifications are off.
        val muted = !getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
        if (ime != null && muted && Updater.confirmIntent != null && !updateOffered) {
            updateOffered = true
            showFeedback("Version ${Updater.state.versionName} is ready", actionLabel = "Install", durationMs = 8000L) {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(Updater.EXTRA_INSTALL, true))
            }
        }
    }

    fun refreshBubble() = scheduleDockRefresh()

    val isListening get() = state == State.RECORDING

    /** The Quick Settings button. The panel closes first, so the app underneath is the one that gets the words. */
    fun onTile() {
        if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        handler.postDelayed({ onMicTap() }, if (state == State.IDLE) 450L else 0L)
    }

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

    private fun isDictationAllowedHere(): Boolean {
        val node = findFocusedEditableNode()
        val pkg = node?.packageName?.toString() ?: activeAppPackage()
        return node?.isPassword != true && pkg !in DictationPrefs.blockedApps(prefs())
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        cancelActiveSession(silent = true)
        instance = null
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        removeOverlays()
        super.onDestroy()
    }

    private fun initLocalModel() {
        localTranscriber = PhoneBackup.load(this)
        Log.i(TAG, if (localTranscriber != null) "Local model ready" else "No local model loaded")
    }

    fun reloadModel() { thread { initLocalModel() } }

    // --- Overlays ---

    private fun showOverlays() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createDockOverlay(wm)
        createLiveBarOverlay(wm)
        createFeedbackOverlay(wm)
        stage = OrbStage(this, wm, onFinish = { if (state == State.RECORDING) stopRecordingAndFinalize() }, onCancel = ::onCancelClicked)
    }

    private fun createDockOverlay(wm: WindowManager) {
        val buttonSize = (BTN_DP * dp).toInt()
        val ringSize = (RING_DP * dp).toInt()
        val pad = (PAD_DP * dp).toInt()

        val holdRingView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x00000000)
                setStroke((2.5f * dp).toInt(), COLOR_PRIMARY_LIGHT)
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

        edgeLeft = prefs().getBoolean(AppPrefs.KEY_OVERLAY_EDGE_LEFT, false)
        freeY = prefs().getInt(AppPrefs.KEY_OVERLAY_Y, screenH / 2 - ringSize / 2)
        keyboardOffset = prefs().getInt(AppPrefs.KEY_OVERLAY_KEYBOARD_OFFSET, (TOOLBAR_OFFSET_DP * dp).toInt())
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
                micWrap.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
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
                                showFeedback("Hold the bubble while you talk")
                            }
                            !startedByPress && ev.actionMasked == MotionEvent.ACTION_UP -> onMicTap()
                        }
                        2 -> {
                            edgeLeft = (params.x + ringSize / 2) < screenW / 2
                            if (imeTop > 0) keyboardOffset = params.y - imeTop else freeY = params.y
                            params.x = edgeX(edgeLeft)
                            wm.updateViewLayout(dock, params)
                            prefs().edit()
                                .putBoolean(AppPrefs.KEY_OVERLAY_EDGE_LEFT, edgeLeft)
                                .putInt(AppPrefs.KEY_OVERLAY_Y, freeY)
                                .putInt(AppPrefs.KEY_OVERLAY_KEYBOARD_OFFSET, keyboardOffset)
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

    private fun createLiveBarOverlay(wm: WindowManager) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = Look.CARD_CORNER * dp
                setColor(COLOR_BAR_BG)
                setStroke((1 * dp).toInt(), COLOR_BAR_STROKE)
            }
            visibility = View.GONE
        }

        // Header row
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams((7 * dp).toInt(), (7 * dp).toInt()).apply {
                marginEnd = (7 * dp).toInt()
            }
            background = circle(COLOR_RECORDING)
        }
        val statusTv = TextView(this).apply {
            textSize = 11.5f
            typeface = Look.regular(context)
            setTextColor(COLOR_TEXT_MUTED)
            text = "Streaming"
        }
        val chipTv = TextView(this).apply {
            textSize = 10.5f
            typeface = Look.strong(context)
            setTextColor(COLOR_PRIMARY_LIGHT)
            setPadding((6 * dp).toInt(), (1 * dp).toInt(), (6 * dp).toInt(), (1 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 5 * dp
                setColor(Look.TINT)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (7 * dp).toInt() }
        }
        val modeTv = TextView(this).apply {
            textSize = 11f
            typeface = Look.regular(context)
            setTextColor(COLOR_TEXT_MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (7 * dp).toInt()
                marginEnd = (8 * dp).toInt()
            }
        }
        val timerTv = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(COLOR_RING)
            text = "0:00"
        }

        header.addView(dot)
        header.addView(statusTv)
        header.addView(chipTv)
        header.addView(modeTv)
        header.addView(timerTv)
        bar.addView(header)

        // Scrollable transcript text (capped to ~92dp height)
        val transcriptTv = TextView(this).apply {
            textSize = 14f
            typeface = Look.regular(context)
            setLineSpacing(2 * dp, 1f)
            setTextColor(COLOR_TEXT_PRIMARY)
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt() }
            isVerticalScrollBarEnabled = false
            addView(transcriptTv)
        }
        bar.addView(scroll)

        // Recovery action row (visible only in ERROR_RETRY)
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
            visibility = View.GONE
        }

        val discardBtn = actionPill("Discard", 0x00000000, COLOR_TEXT_MUTED) { onDiscardFailedClip() }
        val partialBtn = actionPill("Use partial", Look.TINT, COLOR_RING) { onUsePartialClip() }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = (8 * dp).toInt()
        }
        val retryBtn = actionPill("Retry", COLOR_PRIMARY, Look.ON_FILL, bold = true) { onRetryFailedClip() }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = (8 * dp).toInt()
        }
        val reportBtn = actionPill("Copy report", 0x00000000, COLOR_PRIMARY_LIGHT) { copyReport() }
        val keyBtn = actionPill("Fix key", COLOR_PRIMARY, Look.ON_FILL, bold = true) {
            if (panelFix == Problem.Fix.BACKUP) {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(PhoneBackup.EXTRA_OFFER, true))
            } else {
                onDiscardFailedClip()
                openSetup(SetupActivity.Step.KEY)
            }
        }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = (8 * dp).toInt() }
        actionsRow.addView(reportBtn)
        actionsRow.addView(discardBtn)
        actionsRow.addView(partialBtn)
        actionsRow.addView(retryBtn)
        actionsRow.addView(keyBtn)
        bar.addView(actionsRow)

        val hMargin = (10 * dp).toInt()
        val params = WindowManager.LayoutParams(
            screenW - hMargin * 2,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            fromScreenEdge()
            gravity = Gravity.TOP or Gravity.START
            x = hMargin
            // Below the live mic in the corner.
            y = statusBarHeight() + (OrbStage.ORB_DP * dp).toInt()
        }

        wm.addView(bar, params)
        liveBarView = bar
        liveBarParams = params
        liveDot = dot
        liveStatusText = statusTv
        livePresetChip = chipTv
        liveModeText = modeTv
        liveTimerText = timerTv
        liveTranscriptScroll = scroll
        liveTranscriptText = transcriptTv
        liveActionsRow = actionsRow
        usePartialBtn = partialBtn
        fixKeyBtn = keyBtn
        this.retryBtn = retryBtn
    }

    private fun actionPill(
        label: String,
        bgColor: Int,
        textColor: Int,
        bold: Boolean = false,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        typeface = if (bold) Look.strong(context) else Look.regular(context)
        setTextColor(textColor)
        setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
        if (bgColor != 0) {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 99 * dp
                setColor(bgColor)
            }
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener { onClick() }
    }

    private fun createFeedbackOverlay(wm: WindowManager) {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((13 * dp).toInt(), (8 * dp).toInt(), (13 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = Look.CARD_CORNER * dp
                setColor(COLOR_BAR_BG)
                setStroke((1 * dp).toInt(), COLOR_BAR_STROKE)
            }
            alpha = 0f
            visibility = View.GONE
        }

        val tv = TextView(this).apply {
            textSize = 13f
            typeface = Look.regular(context)
            setTextColor(COLOR_TEXT_PRIMARY)
        }
        val undo = TextView(this).apply {
            text = "Use my exact words"
            textSize = 13f
            typeface = Look.strong(context)
            setTextColor(COLOR_PRIMARY_LIGHT)
            setPadding((12 * dp).toInt(), 0, 0, 0)
            visibility = View.GONE
            setOnClickListener {
                val action = feedbackAction
                if (action != null) {
                    feedbackAction = null
                    handler.removeCallbacks(hideFeedback)
                    handler.post(hideFeedback)
                    action()
                } else {
                    onUndoPolishClicked()
                }
            }
        }
        val flag = TextView(this).apply {
            text = "Flag"
            textSize = 13f
            typeface = Look.strong(context)
            setTextColor(COLOR_DOT_OFFLINE)
            setPadding((12 * dp).toInt(), 0, 0, 0)
            visibility = View.GONE
            setOnClickListener { onFlagLastClipClicked() }
        }
        pill.addView(tv)
        pill.addView(undo)
        pill.addView(flag)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            fromScreenEdge()
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarHeight() + (12 * dp).toInt()
        }

        wm.addView(pill, params)
        feedbackView = pill
        feedbackParams = params
        feedbackText = tv
        feedbackUndoBtn = undo
        feedbackFlagBtn = flag
    }

    private fun removeOverlays() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        dockView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        liveBarView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        feedbackView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        stage?.remove()
        stage = null
        dockView = null
        liveBarView = null
        feedbackView = null
    }

    private fun setLiveBarTouchable(touchable: Boolean) {
        val bar = liveBarView ?: return
        val params = liveBarParams ?: return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        params.flags = if (touchable) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        try { wm.updateViewLayout(bar, params) } catch (_: Exception) {}
    }

    private fun setFeedbackTouchable(touchable: Boolean) {
        val view = feedbackView ?: return
        val params = feedbackParams ?: return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        params.flags = if (touchable) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
    }

    private fun showFeedback(
        text: String,
        allowUndoRaw: Boolean = false,
        allowFlag: Boolean = false,
        durationMs: Long = 2200L,
        actionLabel: String? = null,
        action: (() -> Unit)? = null
    ) {
        handler.post {
            feedbackAction = action
            val view = feedbackView ?: return@post
            feedbackText?.text = text
            feedbackUndoBtn?.text = actionLabel ?: "Use my exact words"
            feedbackUndoBtn?.visibility = if (allowUndoRaw || action != null) View.VISIBLE else View.GONE
            feedbackFlagBtn?.visibility = if (allowFlag) View.VISIBLE else View.GONE
            val interactive = allowUndoRaw || allowFlag || action != null
            setFeedbackTouchable(interactive)
            handler.removeCallbacks(hideFeedback)
            view.animate().cancel()
            view.visibility = View.VISIBLE
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(120).start()
            handler.postDelayed(hideFeedback, if (interactive) maxOf(4500L, durationMs) else durationMs)
        }
    }

    private fun updateLiveBar(
        visible: Boolean,
        dotColor: Int = COLOR_RECORDING,
        status: String = "Streaming",
        committed: String = latestCommittedText,
        interim: String = latestInterimText,
        showActions: Boolean = false,
        showUsePartial: Boolean = false,
        fix: Problem.Fix = Problem.Fix.NONE
    ) {
        handler.post {
            val bar = liveBarView ?: return@post
            // With live words in the message box and the live mic in the corner, a panel would only repeat them.
            val wordsInBox = liveTyper?.hasStopped == false && !onPhone && !streamFailedDuringRecording
            if (!visible || (wordsInBox && !showActions)) {
                hidePanel(bar)
                return@post
            }
            liveDot?.background = circle(dotColor)
            liveStatusText?.text = status
            // The language only needs a label when it isn't the usual one.
            livePresetChip?.text = activePreset.badge
            livePresetChip?.visibility = if (activePreset.languageCode == "en") View.GONE else View.VISIBLE

            val ssb = SpannableStringBuilder()
            val c = committed.trim()
            val i = interim.trim()
            if (c.isEmpty() && i.isEmpty()) {
                val placeholder = if (state == State.RECORDING) "Speak now..." else ""
                ssb.append(placeholder)
                ssb.setSpan(ForegroundColorSpan(COLOR_TEXT_MUTED), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                if (c.isNotEmpty()) {
                    ssb.append(c)
                    ssb.setSpan(ForegroundColorSpan(COLOR_TEXT_PRIMARY), 0, c.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (i.isNotEmpty()) {
                    if (c.isNotEmpty()) ssb.append(" ")
                    val start = ssb.length
                    ssb.append(i)
                    ssb.setSpan(ForegroundColorSpan(COLOR_TEXT_PARTIAL), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            liveTranscriptText?.text = ssb
            // The words are already in the message box, so the panel only needs the waves.
            liveTranscriptScroll?.visibility =
                if (liveTyper?.isTyping == true && !showActions) View.GONE else View.VISIBLE
            liveTranscriptScroll?.let { sv ->
                val maxH = (92 * dp).toInt()
                sv.post {
                    if (sv.height > maxH) {
                        sv.layoutParams.height = maxH
                        sv.requestLayout()
                    }
                    sv.fullScroll(View.FOCUS_DOWN)
                }
            }

            liveActionsRow?.visibility = if (showActions) View.VISIBLE else View.GONE
            usePartialBtn?.visibility = if (showActions && showUsePartial) View.VISIBLE else View.GONE
            panelFix = fix
            fixKeyBtn?.text = if (fix == Problem.Fix.BACKUP) "Get backup" else "Fix key"
            fixKeyBtn?.visibility = if (showActions && fix != Problem.Fix.NONE) View.VISIBLE else View.GONE
            retryBtn?.visibility = if (fix == Problem.Fix.KEY) View.GONE else View.VISIBLE
            setLiveBarTouchable(showActions)
            if (bar.visibility != View.VISIBLE || bar.tag == LEAVING) {
                bar.tag = null
                bar.animate().cancel()
                bar.visibility = View.VISIBLE
                bar.alpha = 0f
                bar.translationY = -12 * dp
                bar.animate().alpha(1f).translationY(0f).setDuration(200).withEndAction(null).start()
            }
        }
    }

    private fun hidePanel(bar: View) {
        setLiveBarTouchable(false)
        if (bar.visibility != View.VISIBLE || bar.tag == LEAVING) return
        bar.tag = LEAVING
        bar.animate().cancel()
        bar.animate().alpha(0f).translationY(-12 * dp).setDuration(160).withEndAction {
            if (bar.tag == LEAVING) {
                bar.visibility = View.GONE
                bar.tag = null
            }
        }.start()
    }

    private fun updateDockVisuals() {
        handler.post {
            val busy = state == State.RECORDING || state == State.POLISHING
            moveOrb()
            // The mic itself moved to the corner, so nothing stays behind.
            setDockAway(busy || stage?.isOut == true, busy && !fingerDown)
            when (state) {
                State.IDLE -> {
                    micButton?.background = Look.mic()
                    spinner?.visibility = View.GONE
                    micBadge?.visibility = View.GONE
                }
                State.RECORDING -> {
                    micButton?.background = circle(COLOR_RECORDING)
                    spinner?.visibility = View.GONE
                    if (!activePreset.isDefault) {
                        micBadge?.text = activePreset.badge
                        micBadge?.visibility = View.VISIBLE
                    } else {
                        micBadge?.visibility = View.GONE
                    }
                }
                State.POLISHING -> {
                    micButton?.background = Look.mic()
                    spinner?.visibility = if (stage?.isOut == true) View.GONE else View.VISIBLE
                    if (!activePreset.isDefault) {
                        micBadge?.text = activePreset.badge
                        micBadge?.visibility = View.VISIBLE
                    } else {
                        micBadge?.visibility = View.GONE
                    }
                }
                State.ERROR_RETRY -> {
                    micButton?.background = Look.mic(intArrayOf(COLOR_ERROR))
                    spinner?.visibility = View.GONE
                    micBadge?.visibility = View.GONE
                }
            }
        }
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
                stage.goOut(x, y, disc, edgeLeft, statusBarHeight() + (2 * dp).toInt(), screenW)
            }
            State.POLISHING -> stage.think()
            State.IDLE, State.ERROR_RETRY -> stage.goBack(x, y, disc) {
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
            finishAndInject(raw, rawTextForUndo = null, badge = activePreset.badge, polished = false,
                customFeedback = "Inserted as spoken")
            return
        }
        cancelActiveSession(silent = false)
    }

    private fun cancelActiveSession(silent: Boolean) {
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

        wavRecorder?.abortAndDelete()
        wavRecorder = null

        clearLiveWords()
        failedClip = null
        latestCommittedText = ""
        latestInterimText = ""
        state = State.IDLE
        updateDockVisuals()
        updateLiveBar(visible = false)
        scheduleDockRefresh()
        if (!silent) showFeedback("Dictation cancelled", allowUndoRaw = false, durationMs = 1500L)
    }

    private fun startRecording(preset: ShortcutPreset) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            refuse("The microphone isn't allowed yet", SetupActivity.Step.MICROPHONE)
            return
        }

        phoneNote = null
        val limited = !prefs().getBoolean(AppPrefs.KEY_USE_LOCAL, false) && PhoneBackup.shouldUseNow(this)
        if (limited) phoneNote = "Google's free limit is used up for now, so your phone wrote this"
        val useLocal = limited || prefs().getBoolean(AppPrefs.KEY_USE_LOCAL, false)
        onPhone = useLocal
        val useElevenLabs = AppPrefs.isElevenLabs(prefs())
        val sttKey = AppPrefs.activeSttApiKey(prefs())
        if (!useLocal && sttKey.isBlank()) {
            refuse(if (useElevenLabs) "Your ElevenLabs key isn't saved yet" else "Your Google key isn't saved yet",
                SetupActivity.Step.KEY)
            return
        }

        if (!isDictationAllowedHere()) {
            refuse("Dictation is off for this box")
            return
        }

        val gen = sessionGen.incrementAndGet()
        targetPackage = findFocusedEditableNode()?.packageName?.toString() ?: activeAppPackage()
        Diag.log(this, "start in $targetPackage, keyboard ${if (imeTop > 0) "up" else "not up"}")
        timings = Timings()
        nextLiveWrite = 0L
        audioPeak = 0
        voiceFocus = null
        partialCount = 0
        liveWords = ""
        endFixWatch()
        liveTyper = if (DictationPrefs.liveTyping(prefs())) {
            findFocusedEditableNode()?.takeIf { it.isEditable && !it.isPassword }?.let { box ->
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
        streamQuotaExceeded = false
        latestCommittedText = ""
        latestInterimText = ""
        lastLiveDraftText = ""
        failedClip = null
        lastRawForUndo = null
        lastSavedClipId = null

        // The message so far and the last few dictations here help with unclear words. The chat itself only
        // goes along when the person has turned that on.
        activeContext = if (preset.postProcess && !useLocal) {
            val focused = findFocusedEditableNode()
            ScreenContextCapture.capture(this, focused, RecentWords.of(targetPackage), DictationPrefs.readChat(prefs()))
                .takeUnless { it.screenText.isBlank() && it.textBeforeCursor.isBlank() && it.recentDictations.isEmpty() }
        } else null

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, CHUNK_BYTES * 8)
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
        liveTimerText?.text = "0:00"
        handler.removeCallbacks(timerTicker)
        handler.post(timerTicker)

        // Start cloud live WebSocket stream when not in local mode
        if (!useLocal) {
            updateLiveBar(
                visible = true,
                dotColor = COLOR_RECORDING,
                status = "Listening",
                committed = "",
                interim = ""
            )
            val streamListener = object : StreamListener {
                override fun onReady() = timings.mark(Timings.Step.READY)

                override fun onTranscriptUpdate(committed: String, interim: String) {
                    if (gen != sessionGen.get()) return
                    timings.words()
                    latestCommittedText = committed
                    latestInterimText = interim
                    val draft = listOf(committed.trim(), interim.trim())
                        .filter { it.isNotEmpty() }.joinToString(" ")
                    if (draft.isNotEmpty()) {
                        lastLiveDraftText = draft
                        handler.post { if (gen == sessionGen.get()) onLiveWords(draft) }
                    }
                    if (state == State.RECORDING) {
                        updateLiveBar(
                            visible = true,
                            dotColor = if (streamFailedDuringRecording) COLOR_DOT_OFFLINE else COLOR_RECORDING,
                            status = if (streamFailedDuringRecording) "Still recording" else "Listening",
                            committed = committed,
                            interim = interim
                        )
                    }
                }

                override fun onFinalized(fullText: String) {
                    if (gen != sessionGen.get()) return
                    handler.post {
                        if (gen != sessionGen.get()) return@post
                        val finalRaw = fullText.trim()
                        // Speech services sometimes make up a word out of a bump or a hum.
                        if ((voiceFocus?.voicedMs ?: 0) < VoiceFocus.MIN_SPEECH_MS) {
                            wavRecorder?.abortAndDelete()
                            resetToIdle("I didn't hear any words. Try again a little closer.", report = true)
                        } else if (finalRaw.isEmpty()) {
                            val wavPath = wavRecorder?.wavFile?.absolutePath
                            if (wavPath != null && File(wavPath).length() > 1000) {
                                transcribeSavedWavFallback(gen, wavPath, preset, "")
                            } else {
                                resetToIdle("I didn't hear any words. Try again a little louder.", report = true)
                            }
                        } else {
                            latestCommittedText = finalRaw
                            latestInterimText = ""
                            onStage1Complete(gen, finalRaw, preset, wavRecorder?.wavFile?.absolutePath)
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
                            updateLiveBar(
                                visible = true,
                                dotColor = COLOR_DOT_OFFLINE,
                                status = if (quota) "Out of credits · Still recording" else "Still recording",
                                committed = latestCommittedText,
                                interim = if (quota) "[will switch to local model on stop]" else "[live words stopped, but your voice is being saved]"
                            )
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
                                resetToIdle(Problem.explain(message).text, report = true)
                            }
                        }
                    }
                }
            }
            liveSession = if (useElevenLabs) {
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
            if (preset.postProcess) PostProcessor.warmUp(AppPrefs.cleanupBaseUrl(prefs()))
        } else {
            updateLiveBar(
                visible = true,
                dotColor = COLOR_RECORDING,
                status = "Listening",
                committed = "",
                interim = "Your words appear when you finish"
            )
        }

        thread(name = "pw-audio-capture") {
            // The microphone opens only after the tone has finished, so the tone is never recorded.
            StartTone.playAndWait(this)
            if (!recordingActive.get() || gen != sessionGen.get()) return@thread
            try {
                recorder.startRecording()
            } catch (e: IllegalStateException) {
                // Also happens when the person let go during the tone, which is not a fault.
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
                    focus.process(buf, n)
                    diskRecorder.write(buf, 0, n)
                    meter.feed(buf, n)
                    stage?.hearing = focus.speaking
                    if (!useLocal && !streamFailedDuringRecording) {
                        liveSession?.sendPcm(buf, n)
                    }
                } else if (n < 0) {
                    break
                }
            }
        }
    }

    private fun stopRecordingAndFinalize() {
        val gen = sessionGen.get()
        timings.mark(Timings.Step.STOP)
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
        if (audioPeak == 0) {
            diskRec.abortAndDelete()
            liveSession?.cancel()
            resetToIdle("Your phone sent only silence. Another app may be using the microphone.", report = true)
            return
        }

        state = State.POLISHING
        updateDockVisuals()

        if (onPhone) {
            updateLiveBar(
                visible = true,
                dotColor = COLOR_PRIMARY_LIGHT,
                status = "Writing it down",
                committed = "",
                interim = "Processing..."
            )
            transcribeOnPhone(gen, wavFile, activePreset)
            return
        }

        if (streamQuotaExceeded) {
            liveSession?.cancel()
            liveSession = null
            handleOutOfCreditsFallback(gen, wavFile.absolutePath, activePreset, latestCommittedText, "Out of credits")
        } else if (streamFailedDuringRecording || liveSession == null) {
            liveSession?.cancel()
            liveSession = null
            // Attempt immediate REST transcription of saved WAV; falls into ERROR_RETRY if still offline
            transcribeSavedWavFallback(gen, wavFile.absolutePath, activePreset, latestCommittedText)
        } else {
            updateLiveBar(
                visible = true,
                dotColor = COLOR_PRIMARY_LIGHT,
                status = "Writing it down",
                committed = latestCommittedText,
                interim = latestInterimText
            )
            liveSession?.finish()
        }
    }

    private fun transcribeOnPhone(gen: Long, wavFile: File, preset: ShortcutPreset) {
        onPhone = true
        thread(name = "pw-local-start") {
            if (localTranscriber == null) initLocalModel()
            val local = localTranscriber
            handler.post {
                if (gen != sessionGen.get()) return@post
                if (local != null) transcribeLocalFromWav(gen, wavFile, local, preset)
                else resetToIdle("The on-phone speech model isn't ready. Download it in Hold to Talk.")
            }
        }
    }

    /** Google couldn't do it. Lets the phone finish the job if it can, else explains and keeps the recording. */
    private fun googleFailed(gen: Long, wavPath: String, preset: ShortcutPreset, partial: String, error: String) {
        if (Problem.isLimit(error)) PhoneBackup.googleHitLimit()
        val wavFile = File(wavPath)
        if (Problem.explain(error).fix != Problem.Fix.BACKUP || !PhoneBackup.isReady(this) || !wavFile.exists()) {
            enterOfflineRetryState(wavPath, preset, partial, error)
            return
        }
        Diag.log(this, "using the phone instead: $error")
        phoneNote = if (Problem.isLimit(error)) "Google's free limit is used up for now, so your phone wrote this"
            else "Google wasn't reachable, so your phone wrote this"
        updateLiveBar(visible = true, dotColor = COLOR_PRIMARY_LIGHT, status = "Writing it down on your phone",
            committed = partial, interim = "")
        transcribeOnPhone(gen, wavFile, preset)
    }

    private fun transcribeLocalFromWav(
        gen: Long,
        wavFile: File,
        transcriber: LocalTranscriber,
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
                val text = transcriber.transcribe(samples, SAMPLE_RATE)
                handler.post {
                    if (gen != sessionGen.get()) return@post
                    if (text.isBlank()) {
                        resetToIdle("I didn't hear any words. Try again a little louder.", report = true)
                    } else {
                        onStage1Complete(gen, text.trim(), preset, wavFile.absolutePath)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Local transcription failed", e)
                handler.post {
                    if (gen != sessionGen.get()) return@post
                    resetToIdle("Local error: ${e.message}")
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

        updateLiveBar(
            visible = true,
            dotColor = COLOR_PRIMARY_LIGHT,
            status = "Trying again",
            committed = partialSoFar,
            interim = "Sending your recording..."
        )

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

    private fun onStage1Complete(gen: Long, rawText: String, preset: ShortcutPreset, wavPath: String?) {
        liveSession = null
        timings.mark(Timings.Step.WORDS)
        val durationSec = wavRecorder?.durationSeconds()
            ?: ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt().coerceAtLeast(1)

        if (!preset.postProcess) {
            saveClipRecord(wavPath, durationSec, preset, rawText, rawText, RecordingStore.STATUS_COMPLETED)
            finishAndInject(rawText, rawTextForUndo = null, badge = preset.badge, polished = false)
            return
        }

        val words = DictationPrefs.words(prefs())
        val offlineText = Cleanup.offline(rawText, words)
        val cleanupKey = AppPrefs.effectiveCleanupApiKey(prefs())
        // On-phone mode keeps everything on the phone, cleanup included.
        val style = DictationPrefs.style(prefs())
        if (cleanupKey.isBlank() || onPhone ||
            activeContext?.isEmpty() != false && Cleanup.isAlreadyClean(rawText, offlineText, style, preset.languageCode)) {
            saveClipRecord(wavPath, durationSec, preset, rawText, offlineText, RecordingStore.STATUS_COMPLETED)
            finishAndInject(offlineText, rawTextForUndo = rawText.takeIf { it != offlineText },
                badge = preset.badge, polished = true)
            return
        }
        pendingRaw = rawText
        // Show the quick tidy-up at once. The finished version takes its place a moment later.
        handler.removeCallbacks(typeLive)
        liveWords = ""
        liveTyper?.update(offlineText)
        timings.cleanedByGoogle()

        updateLiveBar(
            visible = true,
            dotColor = COLOR_PRIMARY_LIGHT,
            status = "Cleaning it up",
            committed = rawText,
            interim = ""
        )

        activeCleanupCall = PostProcessor.process(
            rawText = rawText,
            prompt = Cleanup.prompt(AppPrefs.cleanupPrompt(prefs()), words, style),
            apiKey = cleanupKey,
            baseUrl = AppPrefs.cleanupBaseUrl(prefs()),
            model = AppPrefs.cleanupModel(prefs()),
            context = activeContext,
            languageCode = preset.languageCode,
            names = words.map { it.canonical }
        ) { result ->
            handler.post {
                if (gen != sessionGen.get()) return@post
                activeCleanupCall = null
                val finalText = result.text?.takeIf { it.isNotBlank() }
                if (finalText != null) {
                    saveClipRecord(wavPath, durationSec, preset, rawText, finalText, RecordingStore.STATUS_COMPLETED)
                    val undoAvailable = finalText != rawText
                    finishAndInject(
                        text = finalText,
                        rawTextForUndo = if (undoAvailable) rawText else null,
                        badge = preset.badge,
                        polished = undoAvailable
                    )
                } else {
                    Diag.log(this, "cleanup used phone rules: ${result.error}")
                    Log.w(TAG, "Cleanup fell back to offline rules: ${result.error}")
                    saveClipRecord(wavPath, durationSec, preset, rawText, offlineText, RecordingStore.STATUS_COMPLETED)
                    finishAndInject(
                        text = offlineText,
                        rawTextForUndo = rawText.takeIf { it != offlineText },
                        badge = preset.badge,
                        polished = true,
                        customFeedback = "Inserted with basic cleanup"
                    )
                }
            }
        }
    }

    private fun finishAndInject(
        text: String,
        rawTextForUndo: String?,
        badge: String,
        polished: Boolean,
        customFeedback: String? = null
    ) {
        lastRawForUndo = rawTextForUndo
        pendingRaw = null
        recordHistory(text)
        wavRecorder = null
        failedClip = null
        state = State.IDLE
        updateDockVisuals()
        updateLiveBar(visible = false)

        timings.mark(Timings.Step.DONE)
        Diag.log(this, timings.summary())
        val msg = customFeedback ?: phoneNote ?: "Inserted"
        phoneNote = null
        injectText(text, feedback = msg, allowUndoRaw = rawTextForUndo != null)
    }

    private fun handleOutOfCreditsFallback(
        gen: Long,
        wavPath: String,
        preset: ShortcutPreset,
        partialSoFar: String,
        errorReason: String
    ) {
        val wavFile = File(wavPath)
        val installedModels = LocalTranscriber.availableModels(this)
        if (localTranscriber == null && installedModels.isEmpty()) {
            enterOfflineRetryState(
                wavPath, preset, partialSoFar,
                "Out of credits — download a local model or switch provider in Settings",
                headerLabel = "Out of credits · Audio saved"
            )
            return
        }

        // Persist local mode until the user manually re-enables cloud in Settings
        prefs().edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).apply()
        showFeedback("Out of credits. Switched to the on-phone model.")
        updateLiveBar(
            visible = true,
            dotColor = COLOR_DOT_OFFLINE,
            status = "Out of credits · Using local model",
            committed = partialSoFar,
            interim = "Transcribing locally..."
        )

        val readyLocal = localTranscriber
        if (readyLocal != null) {
            transcribeLocalFromWav(gen, wavFile, readyLocal, preset)
        } else {
            thread(name = "pw-local-fallback-load") {
                val chosen = prefs().getString(AppPrefs.KEY_LOCAL_MODEL, "")
                    ?.takeIf { it.isNotBlank() && it in installedModels }
                    ?: installedModels.first()
                prefs().edit().putString(AppPrefs.KEY_LOCAL_MODEL, chosen).apply()
                val loaded = LocalTranscriber.create(this, chosen)
                localTranscriber = loaded
                handler.post {
                    if (gen != sessionGen.get()) return@post
                    if (loaded != null) {
                        transcribeLocalFromWav(gen, wavFile, loaded, preset)
                    } else {
                        enterOfflineRetryState(
                            wavPath, preset, partialSoFar, errorReason,
                            headerLabel = "Out of credits · Audio saved"
                        )
                    }
                }
            }
        }
    }

    private fun enterOfflineRetryState(
        wavPath: String,
        preset: ShortcutPreset,
        partialText: String,
        errorReason: String,
        headerLabel: String = "Didn't work · Recording saved"
    ) {
        Diag.log(this, "failed: $errorReason")
        val problem = Problem.explain(errorReason)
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
        liveTimerText?.text = formatDuration(durationSec)
        updateLiveBar(
            visible = true,
            dotColor = COLOR_DOT_ERROR,
            status = headerLabel,
            committed = partialText,
            interim = (if (partialText.isBlank()) problem.text else "[${problem.text}]") +
                if (problem.fix == Problem.Fix.BACKUP && !PhoneBackup.isReady(this)) " A small download lets your phone take over when this happens." else "",
            showActions = true,
            showUsePartial = partialText.isNotBlank(),
            // Once the backup is on the phone there is nothing left to offer.
            fix = problem.fix.takeUnless { it == Problem.Fix.BACKUP && PhoneBackup.isReady(this) } ?: Problem.Fix.NONE
        )
    }

    private fun onRetryFailedClip() {
        val clip = failedClip ?: return
        val gen = sessionGen.incrementAndGet()
        val preset = ShortcutStore.findById(prefs(), clip.presetId)
        activePreset = preset
        activeClipId = clip.id
        state = State.POLISHING
        updateDockVisuals()
        transcribeSavedWavFallback(gen, clip.wavPath, preset, clip.partialText)
    }

    private fun onUsePartialClip() {
        val clip = failedClip ?: return
        val text = clip.partialText.trim()
        if (text.isEmpty()) return
        state = State.IDLE
        failedClip = null
        wavRecorder = null
        updateDockVisuals()
        updateLiveBar(visible = false)
        injectText(text, feedback = "${clip.presetBadge} · Partial inserted (audio kept)", allowUndoRaw = false)
    }

    private fun onDiscardFailedClip() {
        val clip = failedClip
        if (clip != null) RecordingStore.deleteClip(this, clip.id)
        clearLiveWords()
        failedClip = null
        wavRecorder = null
        state = State.IDLE
        updateDockVisuals()
        updateLiveBar(visible = false)
        showFeedback("Saved clip discarded", allowUndoRaw = false, durationMs = 1500L)
    }

    private fun onUndoPolishClicked() {
        val raw = lastRawForUndo ?: return
        lastRawForUndo = null
        handler.removeCallbacks(hideFeedback)
        feedbackView?.visibility = View.GONE
        setFeedbackTouchable(false)
        if (replaceLastInserted(raw)) {
            showFeedback("Replaced with your exact words", durationMs = 1800L)
            return
        }
        val clip = ClipData.newPlainText("dictation", raw)
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        showFeedback("Raw transcript copied to clipboard", allowUndoRaw = false, durationMs = 2200L)
    }

    private fun onFlagLastClipClicked() {
        val id = lastSavedClipId ?: return
        RecordingStore.setFlagged(this, id, true)
        lastSavedClipId = null
        showFeedback("Flagged for review", allowUndoRaw = false, allowFlag = false, durationMs = 1800L)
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
        lastSavedClipId = clip.id
    }

    private fun recordHistory(text: String) = RecentWords.add(targetPackage, text)

    /** Says why dictation can't start. Shown by the bubble itself because Android hides an app's toasts here. */
    private fun refuse(reason: String, fix: SetupActivity.Step? = null) {
        Diag.log(this, "refused: $reason")
        if (fix == null) showFeedback(reason, durationMs = 3500L)
        else showFeedback(reason, durationMs = 8000L, actionLabel = "Fix it") { openSetup(fix) }
    }

    private fun openSetup(step: SetupActivity.Step) = startActivity(
        Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_STEP, step.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    )

    private fun copyReport() {
        Diag.copyReport(this)
        showFeedback("Report copied. Paste it to Claude.", durationMs = 3500L)
    }

    private fun resetToIdle(msg: String, report: Boolean = false) {
        Diag.log(this, "ended: $msg")
        clearLiveWords()
        wavRecorder = null
        liveSession = null
        state = State.IDLE
        updateDockVisuals()
        updateLiveBar(visible = false)
        if (report) showFeedback(msg, durationMs = 6000L, actionLabel = "Copy report") { copyReport() }
        else showFeedback(msg, durationMs = 3500L)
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
        if (!waiting) handler.postDelayed(typeLive, maxOf(0L, nextLiveWrite - SystemClock.uptimeMillis()))
    }

    private fun typeLiveWords() {
        val words = liveWords
        liveWords = ""
        val typer = liveTyper ?: return
        if (typer.hasStopped || (state != State.RECORDING && state != State.POLISHING)) return
        val begun = SystemClock.uptimeMillis()
        typer.update(words)
        val took = SystemClock.uptimeMillis() - begun
        timings.boxWrite(took)
        // A slow app gets more time between changes, so it never falls behind.
        nextLiveWrite = begun + took + maxOf(LIVE_TYPING_MS, took)
        if (typer.hasStopped) Diag.log(this, "live words stopped, the box holds something else")
    }

    private fun clearLiveWords() {
        handler.removeCallbacks(typeLive)
        liveWords = ""
        liveTyper?.cancel()
        liveTyper = null
    }

    private fun copy(text: String) = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .setPrimaryClip(ClipData.newPlainText("dictation", text))

    private fun injectText(
        text: String,
        feedback: String? = "Inserted",
        allowUndoRaw: Boolean = false,
        allowFlag: Boolean = false
    ) {
        handler.removeCallbacks(typeLive)
        val typer = liveTyper
        liveTyper = null
        when (typer?.finish(text)) {
            LiveTyper.Result.DONE -> {
                Diag.log(this, "live words replaced with ${text.length} characters")
                lastInserted = text.trim()
                watchForFixes(text)
                feedback?.let { showFeedback(it, allowUndoRaw = allowUndoRaw, allowFlag = allowFlag) }
                scheduleDockRefresh()
                return
            }
            LiveTyper.Result.BOX_CHANGED -> {
                // Pasting now would repeat words that are already in the box.
                Diag.log(this, "box changed during dictation, copied")
                copy(text)
                showFeedback("You edited the message, so the cleaned version was copied instead.", durationMs = 4500L)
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
            feedback?.let { showFeedback(it, allowUndoRaw = allowUndoRaw, allowFlag = allowFlag) }
        } else {
            val where = if (node == null) "Copied. Paste it wherever you like." else "Copied. Long-press the text box to paste."
            showFeedback(where, allowUndoRaw = allowUndoRaw, durationMs = 3500L)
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
            val used = fixes.filter { Learner.learn(prefs(), it) }.map { it.meant }
            Diag.log(this, "learned ${used.size} of ${fixes.size} fixes")
            if (used.isNotEmpty() && state == State.IDLE) {
                showFeedback("Learned ${used.joinToString(", ")}", actionLabel = "Undo", durationMs = 4000L) {
                    used.forEach { Learner.forget(prefs(), it) }
                }
            }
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
                showFeedback("Copied. Long-press the text box to paste.", durationMs = 3500L)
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

    /** Swaps the text just inserted for [raw]. Fails safely if the field has changed since. */
    private fun replaceLastInserted(raw: String): Boolean {
        val inserted = lastInserted ?: return false
        val node = findFocusedEditableNode()?.takeIf { it.isEditable && !it.isPassword } ?: return false
        if (node.packageName?.toString().orEmpty() != targetPackage) return false
        val current = node.text?.toString().orEmpty()
        val at = current.lastIndexOf(inserted)
        if (at < 0) return false
        val replacement = if (inserted.startsWith(" ")) " $raw" else raw
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                current.replaceRange(at, at + inserted.length, replacement)
            )
        }
        lastInserted = null
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    // --- Helpers ---

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else (28 * dp).toInt()
    }

    private fun formatDuration(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return "%d:%02d".format(m, s)
    }

    private fun prefs() = getSharedPreferences(AppPrefs.PREFS_NAME, MODE_PRIVATE)
}
