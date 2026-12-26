package com.kafkasl.phonewhisper

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** A Quick Settings button that starts and finishes dictation on any screen, with no bubble in the way. */
class TalkTile : TileService() {
    override fun onStartListening() {
        val on = WhisperAccessibilityService.instance?.isListening == true
        qsTile?.apply {
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() = unlockAndRun {
        val bubble = WhisperAccessibilityService.instance
        if (bubble != null) bubble.onTile() else openSetup()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openSetup() {
        val open = Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(SetupActivity.EXTRA_STEP, SetupActivity.Step.BUBBLE.name)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }

    companion object {
        /** Asks Android to add the button, which takes one tap. False when this Android version can't be asked. */
        fun offer(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < 33) return false
            ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(ctx, TalkTile::class.java), ctx.getString(R.string.tile_label),
                Icon.createWithResource(ctx, R.drawable.ic_mic), ctx.mainExecutor) {}
            return true
        }
    }
}
