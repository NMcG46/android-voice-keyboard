// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.content.Context
import java.io.File

/** Code from outside this app is never loaded: a keyboard sees everything that is typed. */
object PluginTrust {
    fun showRejected(context: Context, plugin: String, reason: String) {
        Log.w("PluginTrust", "rejected $plugin: $reason")
    }

    fun require(context: Context, apk: File) {
        error("plugins are not supported")
    }
}
