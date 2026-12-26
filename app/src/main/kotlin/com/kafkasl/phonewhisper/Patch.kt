package com.kafkasl.phonewhisper

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Builds a new version of the app from the installed one and a small file of changes, in the widely used bsdiff
 * format. The caller must check the result's checksum.
 */
object Patch {
    private const val MOST = 300L * 1024 * 1024

    fun apply(old: File, patch: File, new: File) = RandomAccessFile(old, "r").use { file ->
        // Mapped, so the old app is read from disk as needed and doesn't fill the memory.
        val before = file.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())
        val head = ByteArray(32)
        patch.inputStream().use { full(it, head, 32) }
        if (String(head, 0, 8, Charsets.US_ASCII) != "BSDIFF40") throw IOException("not a patch")
        val steps = number(head, 8)
        val changes = number(head, 16)
        val size = number(head, 24)
        if (steps < 0 || changes < 0 || size !in 0..MOST) throw IOException("damaged patch")
        part(patch, 32).use { control -> part(patch, 32 + steps).use { diff -> part(patch, 32 + steps + changes).use { extra ->
            new.outputStream().buffered(65536).use { out ->
                val step = ByteArray(24)
                val buf = ByteArray(65536)
                val had = ByteArray(65536)
                var made = 0L
                var at = 0L
                while (made < size) {
                    full(control, step, 24)
                    val add = number(step, 0)
                    val insert = number(step, 8)
                    if (add < 0 || insert < 0 || made + add + insert > size) throw IOException("damaged patch")
                    var left = add
                    while (left > 0) {
                        val n = minOf(left, buf.size.toLong()).toInt()
                        full(diff, buf, n)
                        old(before, at, had, n)
                        for (i in 0 until n) buf[i] = (buf[i] + had[i]).toByte()
                        out.write(buf, 0, n)
                        at += n
                        left -= n
                    }
                    left = insert
                    while (left > 0) {
                        val n = minOf(left, buf.size.toLong()).toInt()
                        full(extra, buf, n)
                        out.write(buf, 0, n)
                        left -= n
                    }
                    made += add + insert
                    at += number(step, 16)
                }
            }
        } } }
    }

    /** Bytes outside the old file count as zero, as the format says. */
    private fun old(before: ByteBuffer, at: Long, into: ByteArray, n: Int) {
        if (at >= 0 && at + n <= before.capacity()) {
            before.position(at.toInt())
            before.get(into, 0, n)
        } else for (i in 0 until n) into[i] = if (at + i in 0 until before.capacity()) before.get((at + i).toInt()) else 0
    }

    private fun part(patch: File, from: Long): InputStream {
        val input = patch.inputStream()
        try {
            input.channel.position(from)
            return BZip2CompressorInputStream(input.buffered(65536))
        } catch (e: Exception) {
            input.close()
            throw e
        }
    }

    private fun full(input: InputStream, into: ByteArray, n: Int) {
        var got = 0
        while (got < n) {
            val more = input.read(into, got, n - got)
            if (more < 0) throw EOFException()
            got += more
        }
    }

    /** Eight bytes, lowest first, with the sign in the last bit. */
    private fun number(bytes: ByteArray, at: Int): Long {
        var v = (bytes[at + 7].toLong() and 0x7F)
        for (i in 6 downTo 0) v = (v shl 8) or (bytes[at + i].toLong() and 0xFF)
        return if (bytes[at + 7] < 0) -v else v
    }
}
