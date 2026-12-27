// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Small files with what someone typed or the app learned. An update or a crash at a bad moment must never cost them. */
object KeptFile {
    /**
     * The whole file is on the disk before it takes the old one's place. Without [sync] that isn't waited for, which
     * is for the main thread and for hints that can be learned again.
     */
    @Throws(IOException::class)
    fun write(file: File, text: String, sync: Boolean = true) {
        file.parentFile?.mkdirs()
        val fresh = File(file.path + ".new")
        FileOutputStream(fresh).use {
            it.write(text.toByteArray())
            if (sync) it.fd.sync()
        }
        if (!fresh.renameTo(file)) throw IOException("cannot replace ${file.name}")
    }

    /** What [parse] makes of the file, or null without one. A file it can't read is set aside, so the next save doesn't write over it. */
    fun <T> read(file: File, parse: (String) -> T): T? {
        if (!file.exists()) return null
        return try {
            parse(file.readText())
        } catch (e: Exception) {
            Log.w("KeptFile", "could not read ${file.name}, keeping it aside", e)
            file.renameTo(File(file.path + ".unreadable"))
            null
        }
    }

    /** Also what was set aside, for when someone wants all of it gone. */
    fun delete(file: File) {
        listOf("", ".new", ".unreadable").forEach { File(file.path + it).delete() }
    }
}
