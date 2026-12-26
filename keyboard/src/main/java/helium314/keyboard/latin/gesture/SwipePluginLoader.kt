// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.gesture

import android.content.Context
import com.leanbitlab.leantype.swipe.plugin.SwipeEngineImpl
import com.leanbitlab.leantype.swipe.plugin.SwipeJni
import helium314.keyboard.latin.utils.Log
import java.io.File

/** The swipe engine and its model are part of the app (module :swipe). */
object SwipePluginLoader {
    private const val MODEL = "swipe-model.bin"
    private val engine by lazy { SwipeEngineImpl() }

    fun isInstalled(context: Context) = true

    fun version(context: Context): String? = null

    fun getEngine(context: Context): ISwipeEngine? = if (SwipeJni.loaded) engine else null

    /** The engine reads the model from a file, so it is copied out of the app once. */
    @Synchronized
    fun modelPath(context: Context): String? = try {
        val app = context.applicationContext
        val bytes = app.assets.open(MODEL).use { it.readBytes() }
        val out = File(app.noBackupFilesDir, MODEL)
        if (!out.exists() || !out.readBytes().contentEquals(bytes)) {
            val tmp = File(app.noBackupFilesDir, "$MODEL.tmp")
            tmp.writeBytes(bytes)
            check(tmp.renameTo(out)) { "could not store the swipe model" }
        }
        out.absolutePath
    } catch (e: Exception) {
        Log.e("SwipePluginLoader", "no swipe model", e)
        null
    }

    fun install(context: Context, file: File) = false

    fun remove(context: Context) = Unit
}
