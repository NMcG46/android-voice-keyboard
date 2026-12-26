package com.kafkasl.phonewhisper

import android.content.Context
import android.content.Intent
import android.os.UserManager
import helium314.keyboard.keyboard.KeyboardLook
import helium314.keyboard.latin.App
import helium314.keyboard.latin.voice.KeyboardDictation

/** Starts the keyboard's parts and gives its mic key the same dictation as the bubble. */
class HoldToTalkApp : App() {
    override fun onCreate() {
        super.onCreate()
        KeyboardDictation.factory = ::MicKeyDictation
    }
}

/** Runs a [DictationSession] for the keyboard. */
internal class MicKeyDictation(
    private val context: Context,
    private val field: KeyboardDictation.Field,
    private val listener: KeyboardDictation.Listener
) : KeyboardDictation, DictationSession.Listener {

    private var session: DictationSession? = null
    @Volatile private var waves: WaveView? = null

    override fun start(): Boolean {
        // The key and settings can't be read between a restart and the first unlock.
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) {
            listener.onError("Unlock your phone first, then dictate", false, null)
            return false
        }
        val started = DictationSession(context, this, field.textBefore, field.appPackage)
        session = started
        return started.start()
    }

    override fun stop() { session?.stop() }
    override fun cancel() { session?.cancel() }
    override fun retry() { session?.retry() }
    override fun waves(context: Context) = WaveView(context, 32, KeyboardLook.current.accent).also { waves = it }

    override fun onListening() = listener.onListening()
    override fun onPartial(text: String) = listener.onPartial(text)
    override fun onLevel(level: Float) { waves?.level = level }
    override fun onWorking() = listener.onWorking()
    override fun onFinal(text: String, raw: String) = listener.onFinal(text)

    override fun onError(problem: Problem.Explained, canRetry: Boolean) {
        val screen = when (problem.fix) {
            Problem.Fix.KEY -> setup(SetupActivity.Step.KEY)
            Problem.Fix.MICROPHONE -> setup(SetupActivity.Step.MICROPHONE)
            Problem.Fix.BACKUP -> Intent(context, MainActivity::class.java).putExtra(PhoneBackup.EXTRA_OFFER, true)
            Problem.Fix.NONE -> null
        }
        listener.onError(problem.text, canRetry, screen?.let {
            Runnable { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        })
    }

    private fun setup(step: SetupActivity.Step) =
        Intent(context, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_STEP, step.name)
}
