package com.kafkasl.phonewhisper

import helium314.keyboard.latin.voice.KeyboardDictation.Hearing

/**
 * Turns what the microphone picks up into one of a few plain answers to "is it working?". Counts in recorded time, not
 * by the clock, and is slow to complain: a pause to think is normal.
 */
class HearingSign {
    private var now = 0
    private var changedAt = 0
    private var shown = Hearing.LISTENING
    private var lastClear = NEVER
    private var lastSound = 0
    private var voicedBefore = 0
    private var faintBefore = 0
    /** Clear and faint voice of the last moments, fading. A single bump is not a voice. */
    private var clear = 0.0
    private var faint = 0.0

    /**
     * [ms] of sound went by. [voicedMs] and [faintMs] are the totals of [VoiceFocus]. [words] is true when words came
     * back since the last call, [dead] while the phone has sent nothing but perfect silence.
     */
    fun feed(ms: Int, voicedMs: Int, faintMs: Int, words: Boolean, dead: Boolean): Hearing {
        now += ms
        val newFaint = faintMs - faintBefore
        val newClear = voicedMs - voicedBefore - newFaint
        voicedBefore = voicedMs
        faintBefore = faintMs
        clear = clear * (1 - ms / 1000.0) + newClear
        faint = faint * (1 - ms / 2000.0) + newFaint
        // Words are the best proof there is, however soft the voice.
        if (words || newClear > 0 && clear >= VoiceFocus.MIN_SPEECH_MS) lastClear = now
        if (lastClear == now || newFaint > 0 && faint >= VoiceFocus.MIN_SPEECH_MS) lastSound = now

        val sinceClear = if (lastClear == NEVER) Int.MAX_VALUE else now - lastClear
        val next = when {
            sinceClear < HEARD_FOR -> Hearing.HEARD
            faint >= FAINT_ENOUGH && now > FAINT_AFTER && sinceClear > PAUSE -> Hearing.FAINT
            dead && now > DEAD_AFTER -> Hearing.NOTHING
            now - lastSound > (if (lastClear == NEVER) NOTHING_AFTER else NOTHING_AFTER_WORDS) -> Hearing.NOTHING
            else -> Hearing.LISTENING
        }
        // Good news shows at once. The rest waits until the last words could be read.
        if (next != shown && (next == Hearing.HEARD || now - changedAt >= READABLE)) {
            shown = next
            changedAt = now
        }
        return shown
    }

    private companion object {
        const val NEVER = -1
        const val HEARD_FOR = 1500
        const val FAINT_ENOUGH = 400
        const val FAINT_AFTER = 1500
        /** Someone else in the room may be talking while the owner thinks. */
        const val PAUSE = 5000
        const val DEAD_AFTER = 2000
        const val NOTHING_AFTER = 4000
        const val NOTHING_AFTER_WORDS = 10_000
        const val READABLE = 900
    }
}
