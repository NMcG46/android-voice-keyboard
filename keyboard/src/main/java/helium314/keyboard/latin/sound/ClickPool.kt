// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.sound

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Our key sounds through Android's own player for short sounds, which on some phones is faster than going there directly. */
internal class ClickPool(context: Context, samples: (Int) -> ShortArray) {
    private val pool = SoundPool.Builder().setMaxStreams(12).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val sounds = IntArray(KINDS) { kind ->
        val file = File(context.cacheDir, "click$kind.wav")
        file.writeBytes(wav(samples(kind)))
        pool.load(file.path, 1)
    }

    /** @return false while the sound is still being loaded */
    fun play(kind: Int, left: Float, right: Float) =
        pool.play(sounds[kind % KINDS], left.coerceIn(0f, 1f), right.coerceIn(0f, 1f), 1, 0, 1f) != 0

    fun close() = pool.release()

    companion object {
        private const val KINDS = 4
        private const val RATE = 48000

        fun wav(samples: ShortArray): ByteArray {
            val size = samples.size * 2
            val out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            out.putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            out.put("data".toByteArray()).putInt(size)
            samples.forEach { out.putShort(it) }
            return out.array()
        }
    }
}
