package com.kafkasl.phonewhisper

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

/** A card at the top of the app that appears whenever there is an update to install or a problem to explain. */
class UpdateBanner(private val screen: Activity) : LinearLayout(screen) {
    private val title = TextView(screen).apply { textSize = 19f }
    private val detail = TextView(screen).apply { textSize = 15f }
    private val progress = LinearProgressIndicator(screen).apply { max = 100 }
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
        progress.setIndicatorColor(text)
        progress.trackColor = (text and 0x00FFFFFF) or 0x40000000
        button.backgroundTintList = ColorStateList.valueOf(text)
        button.setTextColor(color(com.google.android.material.R.attr.colorPrimary))
        button.textSize = 17f
        button.setOnClickListener { Updater.installNow(screen) }
        addView(title)
        addView(detail)
        val wide = { top: Int -> LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) } }
        addView(progress, wide(14))
        addView(button, wide(10))
        refresh()
    }

    fun refresh() {
        val s = Updater.state
        val allowed = screen.packageManager.canRequestPackageInstalls()
        // A failed check with nothing to install is only worth mentioning in the version row.
        val show = s.version > 0 && s.stage != Updater.Stage.IDLE
        visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val working = s.stage == Updater.Stage.DOWNLOADING || s.stage == Updater.Stage.INSTALLING
        title.text = when (s.stage) {
            Updater.Stage.FAILED -> "Update didn't finish"
            Updater.Stage.INSTALLING -> "Installing update"
            Updater.Stage.DOWNLOADING -> "Downloading update"
            else -> "Update available"
        }
        detail.text = when {
            working || s.stage == Updater.Stage.FAILED -> s.text
            !allowed -> "Version ${s.versionName} is ready. Tap below, turn on \"Allow from this source\", then come back."
            s.stage == Updater.Stage.CONFIRM -> "Tap Install, then tap Update on your phone's own message."
            else -> s.text
        }
        progress.visibility = if (working) View.VISIBLE else View.GONE
        if (s.stage == Updater.Stage.DOWNLOADING) {
            progress.isIndeterminate = false
            progress.setProgressCompat(s.percent, false)
        } else if (working && !progress.isIndeterminate) {
            progress.visibility = View.INVISIBLE
            progress.isIndeterminate = true
            progress.visibility = View.VISIBLE
        }
        button.visibility = if (working) View.GONE else View.VISIBLE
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
