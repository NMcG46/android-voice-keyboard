// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.view.View

/** One dictation, from microphone to finished text. The app provides it through [factory]. Main thread only. */
interface KeyboardDictation {
    /** Every call arrives on the main thread. */
    interface Listener {
        fun onListening()
        fun onPartial(text: String)
        fun onWorking()
        fun onFinal(text: String)
        /** A fuller result, seconds or minutes after [onFinal] when that one was missing words. */
        fun onBetter(text: String)
        /** Nothing was said: ends without a message and types nothing. */
        fun onNothing()
        /** [fix] opens the screen where the user can solve it, null if there is none */
        fun onError(message: String, retry: Boolean, fix: Runnable?)
    }

    /** false if it can't begin, the reason has then been reported to [Listener.onError] */
    fun start(): Boolean
    fun stop()
    fun cancel()
    fun retry()
    /** bars that follow the sound, null if there are none */
    fun waves(context: Context): View?

    /** What the message box holds before the cursor and the app it is in. Both are empty for private boxes. */
    class Field(val textBefore: String = "", val appPackage: String = "")

    /** Follows one box after a dictation, to learn from the fixes made in it. */
    interface Corrections {
        /** Looks at the box again. False once there is nothing left to follow. */
        fun check(): Boolean
        fun finish()
    }

    companion object {
        /** Starts following the box: takes the words said and a way to read the box. Null if learning is off. */
        @Volatile
        var corrections: ((Context, String, () -> String?) -> Corrections?)? = null

        @Volatile
        var factory: ((Context, Field, Listener) -> KeyboardDictation)? = null
    }
}
