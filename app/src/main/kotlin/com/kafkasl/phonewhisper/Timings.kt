package com.kafkasl.phonewhisper

import android.os.SystemClock

/**
 * How long each part of one dictation took, for the report. It holds times and counts, never words.
 * Safe to use from any thread.
 */
class Timings(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    enum class Step { MIC, READY, FIRST_WORDS, STOP, WORDS, DONE }

    private val begun = clock()
    private val at = mutableMapOf<Step, Long>()
    private var lastUpdate = 0L
    private var updates = 0
    private var longestGap = 0L
    private var writes = 0
    private var writeTotal = 0L
    private var writeMax = 0L
    private var cleanedBy = "phone"

    /** Only the first mark of each step counts. */
    @Synchronized fun mark(step: Step) { at.putIfAbsent(step, clock()) }

    /** New live words arrived from the speech service. */
    @Synchronized fun words() {
        val now = clock()
        if (updates++ > 0 && Step.STOP !in at) longestGap = maxOf(longestGap, now - lastUpdate)
        lastUpdate = now
        mark(Step.FIRST_WORDS)
    }

    @Synchronized fun boxWrite(ms: Long) {
        writes++
        writeTotal += ms
        writeMax = maxOf(writeMax, ms)
    }

    @Synchronized fun cleanedByGoogle() { cleanedBy = "Google" }

    @Synchronized fun summary(): String {
        fun between(from: Long?, to: Step) = at[to]?.let { end -> from?.let { "${end - it}" } } ?: "-"
        return "timing in ms: mic ${between(begun, Step.MIC)}, service ${between(begun, Step.READY)}, " +
            "first words ${between(begun, Step.FIRST_WORDS)}, $updates updates (longest gap $longestGap), " +
            "$writes box writes (average ${if (writes == 0) 0 else writeTotal / writes}, longest $writeMax). " +
            "After stop: words ${between(at[Step.STOP], Step.WORDS)}, " +
            "cleanup by $cleanedBy ${between(at[Step.WORDS], Step.DONE)}, total ${between(at[Step.STOP], Step.DONE)}"
    }
}
