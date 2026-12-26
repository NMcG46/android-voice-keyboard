package com.kafkasl.phonewhisper

import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Live words without the internet. The speech model reads whole pieces of sound rather than a stream, so this reads
 * the newest piece again and again while the person talks. A piece that gets long is cut at a quiet moment and
 * settled for good, which keeps the work, the memory and the wait at the end small however long the message is.
 */
class OnPhoneLive(
    /** Loads the speech model. Slow, and null when there is none. */
    private val load: () -> Reader?,
    private val listener: StreamListener
) : LiveStreamSession {
    fun interface Reader { fun read(samples: FloatArray): String }

    private sealed class Part {
        class Sound(val pcm: ByteArray) : Part()
        object End : Part()
    }

    private val parts = LinkedBlockingQueue<Part>()
    @Volatile private var cancelled = false

    /** The sound that isn't settled yet. */
    private var open = FloatArray(RATE * 16)
    private var size = 0
    /** How much of [open] the last guess had heard. */
    private var read = 0
    private var loudest = 0f
    private var settled = ""
    private var guess = ""

    init { thread(name = "dictation-live-on-phone") { run() } }

    override fun sendPcm(pcm: ByteArray, length: Int) { if (!cancelled) parts.put(Part.Sound(pcm.copyOf(length))) }
    override fun finish() { parts.put(Part.End) }
    override fun cancel() {
        cancelled = true
        parts.put(Part.End)
    }

    private fun run() {
        try {
            val reader = load() ?: return fail("on-phone model missing")
            if (cancelled) return
            listener.onReady()
            // How much new sound to wait for. A slow phone waits longer, so it never falls behind or runs hot.
            var wait = SOONEST
            while (true) {
                var part = parts.take()
                var ended = false
                while (true) {
                    if (part is Part.Sound) add(part.pcm) else ended = true
                    part = parts.poll() ?: break
                }
                if (cancelled) return
                while (size > MOST) settle(reader)
                if (ended) {
                    if (size > read) guess = reader.read(open.copyOf(size))
                    if (!cancelled) listener.onFinalized(join(settled, guess))
                    return
                }
                if (size - read < wait || !hasNewVoice()) continue
                val began = System.nanoTime()
                guess = reader.read(open.copyOf(size))
                read = size
                wait = ((System.nanoTime() - began) / 1e9 * RATE * REST).toInt().coerceIn(SOONEST, LATEST)
                if (!cancelled && (guess.isNotEmpty() || settled.isNotEmpty())) listener.onTranscriptUpdate(settled, guess)
            }
        } catch (e: Throwable) {
            // Also a phone that runs out of memory. The recording is safe, so this must not take the app down.
            fail("on-phone error: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}")
        }
    }

    private fun fail(why: String) { if (!cancelled) listener.onError(why, join(settled, guess)) }

    private fun add(pcm: ByteArray) {
        val more = pcm.size / 2
        if (size + more > open.size) open = open.copyOf(maxOf(open.size * 2, size + more))
        for (i in 0 until more) {
            val s = ((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)) / 32768f
            loudest = maxOf(loudest, abs(s))
            open[size++] = s
        }
    }

    /** Pauses cost nothing: without anything louder than the background there is nothing new to read. */
    private fun hasNewVoice() = (read until size).any { abs(open[it]) > loudest * QUIET }

    private fun settle(reader: Reader) {
        val cut = LocalTranscriber.quietest(open, MOST / 2, MOST, RATE)
        settled = join(settled, reader.read(open.copyOf(cut)))
        System.arraycopy(open, cut, open, 0, size - cut)
        size -= cut
        read = 0
        guess = ""
    }

    private fun join(a: String, b: String) = LocalTranscriber.joinPieces(listOf(a, b))

    companion object {
        private const val RATE = 16000
        private const val MOST = (LocalTranscriber.PIECE_SECONDS * RATE).toInt()
        private const val SOONEST = RATE * 7 / 10
        private const val LATEST = RATE * 4
        /** The phone rests at least twice as long as it reads. */
        private const val REST = 3
        private const val QUIET = 0.02f

        fun start(ctx: android.content.Context, listener: StreamListener): LiveStreamSession =
            OnPhoneLive({ PhoneBackup.load(ctx)?.let { model -> Reader { model.transcribe(it) } } }, listener)
    }
}
