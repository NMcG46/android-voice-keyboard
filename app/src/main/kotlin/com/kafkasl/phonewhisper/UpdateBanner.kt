package com.kafkasl.phonewhisper

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton

/** A card at the top of the app that appears only when an update needs the person: a tap, a switch, or another try. */
class UpdateBanner(private val screen: Activity) : LinearLayout(screen) {
    private val title = TextView(screen).apply { textSize = 19f }
    private val detail = TextView(screen).apply { textSize = 15f }
    private val button = MaterialButton(screen)

    init {
        orientation = VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        val text = color(com.google.android.material.R.attr.colorOnPrimary)
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(color(com.google.android.material.R.attr.colorPrimary))
        }
        title.setTextColor(text)
        detail.setTextColor(text)
        button.backgroundTintList = ColorStateList.valueOf(text)
        button.setTextColor(color(com.google.android.material.R.attr.colorPrimary))
        button.textSize = 17f
        button.setOnClickListener { Updater.installNow(screen) }
        addView(title)
        addView(detail)
        addView(button, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        refresh()
    }

    fun refresh() {
        val s = Updater.state
        val allowed = screen.packageManager.canRequestPackageInstalls()
        // Everything else happens by itself, and the version row says how it's going.
        val show = s.version > 0 && (s.stage == Updater.Stage.CONFIRM || s.stage == Updater.Stage.FAILED ||
            s.stage == Updater.Stage.READY && !allowed)
        visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        title.text = if (s.stage == Updater.Stage.FAILED) "Update didn't finish" else "Update available"
        detail.text = when {
            s.stage == Updater.Stage.FAILED -> s.text
            !allowed -> "Version ${s.versionName} is ready. Tap below, turn on \"Allow from this source\", then come back."
            s.stage == Updater.Stage.CONFIRM -> "Tap Install, then tap Update on your phone's own message."
            else -> s.text
        }
        button.text = when {
            !allowed -> "Allow updates"
            s.stage == Updater.Stage.FAILED -> "Try again"
            else -> "Install"
        }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun color(attr: Int): Int {
        val ta = screen.obtainStyledAttributes(intArrayOf(attr))
        return ta.getColor(0, 0).also { ta.recycle() }
    }
}
