// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.gif

import android.view.inputmethod.EditorInfo
import androidx.core.view.inputmethod.EditorInfoCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class KlipyTest {
    private fun size(name: String, width: Int, gif: Long, webp: Long) =
        """"$name":{"gif":{"url":"https://static.klipy.com/$name.gif","width":$width,"height":$width,"size":$gif},
            "webp":{"url":"https://static.klipy.com/$name.webp","width":$width,"height":$width,"size":$webp}}"""

    private val answer = """{"result":true,"data":{"data":[
        {"id":7,"title":"Happy","file":{${size("hd", 498, 9_000_000, 300_000)},${size("md", 400, 1_000_000, 90_000)},${size("sm", 220, 200_000, 40_000)},${size("xs", 90, 40_000, 9_000)}},"type":"gif"},
        {"type":"ad","content":"x"}],"current_page":1,"has_next":true}}"""

    private val gif = Klipy.parse(GifKind.GIF, answer).gifs.single()

    @Test fun `reads the answer and leaves out what is not a picture`() {
        assertTrue(Klipy.parse(GifKind.GIF, answer).hasNext)
        assertEquals("7", gif.id)
        assertEquals("Happy", gif.title)
    }

    @Test fun `the panel shows the smallest one that is still sharp`() {
        assertEquals("https://static.klipy.com/sm.webp", gif.preview.url)
    }

    @Test fun `sends the best one that is not too large`() {
        assertEquals("https://static.klipy.com/md.gif", gif.toSend(listOf("gif", "webp"))?.url)
        assertEquals("https://static.klipy.com/hd.webp", gif.toSend(listOf("png", "webp"))?.url)
        assertNull(gif.toSend(listOf("png")))
    }

    @Test fun `picks the format the app takes`() {
        fun editor(vararg mimes: String) = EditorInfo().also { EditorInfoCompat.setContentMimeTypes(it, arrayOf(*mimes)) }
        assertEquals("gif", GifInserter.formats(editor("image/*"), GifKind.GIF).first())
        assertEquals("webp", GifInserter.formats(editor("image/webp"), GifKind.GIF).first())
        assertEquals("webp", GifInserter.formats(editor("image/gif", "image/webp.wasticker"), GifKind.STICKER).first())
        assertEquals("gif", GifInserter.formats(editor("image/gif"), GifKind.STICKER).first())
        assertEquals("png", GifInserter.formats(editor(), GifKind.MEME).first())
    }

    @Test fun `recents survive being saved`() {
        assertEquals(gif, Gif.fromJson(gif.toJson()))
    }
}
