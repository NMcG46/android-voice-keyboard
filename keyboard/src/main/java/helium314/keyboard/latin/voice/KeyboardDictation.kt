// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context

/** One dictation, from microphone to finished text. The app provides it through [factory]. Main thread only. */
interface KeyboardDictation {
    /** Every call arrives on the main thread, except [onLevel]. */
    interface Listener {
        fun onListening()
        fun onPartial(text: String)
        /** loudness from 0 to 1, from any thread */
        fun onLevel(level: Float)
        fun onWorking()
        fun onFinal(text: String)
        /** [fix] opens the screen where the user can solve it, null if there is none */
        fun onError(message: String, retry: Boolean, fix: Runnable?)
    }

    /** false if it can't begin, the reason has then been reported to [Listener.onError] */
    fun start(): Boolean
    fun stop()
    fun cancel()
    fun retry()

    /** What the message box holds before the cursor and the app it is in. Both are empty for private boxes. */
    class Field(val textBefore: String = "", val appPackage: String = "")

    companion object {
        @Volatile
        var factory: ((Context, Field, Listener) -> KeyboardDictation)? = null
    }
}
