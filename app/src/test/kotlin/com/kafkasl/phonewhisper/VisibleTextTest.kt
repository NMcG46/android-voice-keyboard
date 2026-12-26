package com.kafkasl.phonewhisper

import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** What our keyboard sees of the chat it types into. */
@RunWith(RobolectricTestRunner::class)
class VisibleTextTest {
    @Suppress("DEPRECATION")
    private fun node(text: String? = null, says: String? = null, kind: String = "android.view.ViewGroup", vararg children: AccessibilityNodeInfo,
                     change: AccessibilityNodeInfo.() -> Unit = {}) =
        AccessibilityNodeInfo.obtain().also { node ->
            node.text = text
            node.contentDescription = says
            node.className = kind
            node.isVisibleToUser = true
            node.change()
            children.forEach { shadowOf(node).addChild(it) }
        }

    @Test fun `text an app only describes is read, buttons and pictures are not`() = assertEquals(
        "Marcus Bell\ndid you get the quote\nthe downspout is leaking",
        ScreenContextCapture.visibleText(node(children = arrayOf(
            node("Marcus Bell"),
            node(says = "Profile picture of Marcus", kind = "android.widget.ImageView"),
            node(says = "did you get the quote"),
            node(says = "the downspout is leaking, twice", children = arrayOf(node("the downspout is leaking"))),
            node(says = "Send") { isClickable = true }
        ))))

    @Test fun `what is typed and passwords are never read`() = assertEquals("hello there",
        ScreenContextCapture.visibleText(node(children = arrayOf(
            node("hello there"),
            node("my own words", "my own words") { isEditable = true },
            node("secret", "secret") { isPassword = true },
            node("hidden", "hidden") { isVisibleToUser = false }
        ))))

    @Test fun `a long screen loses its top, not the newest message`() {
        val seen = ScreenContextCapture.visibleText(node(children = Array(900) { node("message number $it") }))
        assertTrue(seen.endsWith("message number 899"))
        assertFalse("message number 0\n" in seen)
    }
}
