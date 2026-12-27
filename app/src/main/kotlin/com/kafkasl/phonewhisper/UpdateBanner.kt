package com.kafkasl.phonewhisper

import android.app.Activity
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.android.material.progressindicator.LinearProgressIndicator

/** A card at the top of the app that appears only when an update needs the person, and then shows how the install is going. */
class UpdateBanner(private val screen: Activity) : LinearLayout(screen) {
    private val parts = Parts(screen)
    private val title = parts.text("", 16f, Look.INK, strong = true)
    private val detail = parts.text("", 13.5f)
    private val button = parts.button("") { Updater.installNow(screen) }

    /** Moves by itself while Android installs, because Android doesn't say how far it is. */
    private val bar = LinearProgressIndicator(screen).apply {
        isIndeterminate = true
        trackCornerRadius = parts.dp(3)
        trackThickness = parts.dp(6)
        trackColor = Look.LINE
        setIndicatorColor(Look.ACCENT)
        visibility = View.GONE
    }

    init {
        orientation = VERTICAL
        setPadding(parts.dp(14), parts.dp(14), parts.dp(14), parts.dp(14))
        background = Look.card(screen)
        addView(LinearLayout(screen).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Look.tile(screen, Look.Icon.UPDATE), LayoutParams(parts.dp(38), parts.dp(38)).apply { marginEnd = parts.dp(12) })
            addView(parts.column().apply { addView(title); addView(detail) }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        addView(button, LayoutParams(LayoutParams.MATCH_PARENT, parts.dp(48)).apply { topMargin = parts.dp(12) })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = parts.dp(14) })
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        refresh()
    }

    fun refresh() {
        val s = Updater.state
        val allowed = screen.packageManager.canRequestPackageInstalls()
        // Everything else happens by itself, and the version row says how it's going.
        val installing = Updater.isInstalling
        val show = s.version > 0 && (installing || s.stage == Updater.Stage.CONFIRM || s.stage == Updater.Stage.FAILED ||
            s.stage == Updater.Stage.READY && !allowed)
        if (show != (visibility == View.VISIBLE) || installing != (bar.visibility == View.VISIBLE)) {
            // What is below makes room smoothly instead of jumping.
            (parent as? ViewGroup)?.takeIf { it.isLaidOut }?.let {
                TransitionManager.beginDelayedTransition(it, AutoTransition().setOrdering(TransitionSet.ORDERING_TOGETHER)
                    .setDuration(Look.GLIDE_MS).setInterpolator(Look.EASE))
            }
            visibility = if (show) View.VISIBLE else View.GONE
        }
        bar.visibility = if (show && installing) View.VISIBLE else View.GONE
        button.visibility = if (installing) View.GONE else View.VISIBLE
        if (!show) return
        title.text = if (s.stage == Updater.Stage.FAILED && !installing) "Almost there" else "Something new for you"
        detail.text = when {
            installing -> if (s.stage == Updater.Stage.DOWNLOADING) s.text else Updater.State(Updater.Stage.INSTALLING, s.version).text
            s.stage == Updater.Stage.FAILED -> s.text
            !allowed -> "Version ${s.versionName} is ready. Tap below and turn on \"Allow from this source\", and updates take care of themselves from then on."
            s.stage == Updater.Stage.CONFIRM -> "Tap Install to get it now."
            else -> s.text
        }
        button.text = when {
            !allowed -> "Allow updates"
            s.stage == Updater.Stage.FAILED -> "Try again"
            else -> "Install"
        }
    }
}
