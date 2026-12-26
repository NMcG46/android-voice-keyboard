// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals

class ClipPiecesTest {
    @Test fun codeComesFirst() = assertEquals(
        listOf("482913", "example.com/help"),
        ClipPieces.pick("Go to example.com/help. Your verification code is 482913."))

    @Test fun codeFormats() {
        assertEquals(listOf("123 456"), ClipPieces.pick("123 456 is your login code"))
        assertEquals(listOf("482913"), ClipPieces.pick("G-482913 is your verification code"))
        assertEquals(listOf("X7K2P9"), ClipPieces.pick("Your one-time code: X7K2P9"))
        assertEquals(listOf("4821"), ClipPieces.pick("PIN 4821, valid until 1 May 2026"))
    }

    @Test fun plainNumbersAreNoCodes() {
        assertEquals(emptyList(), ClipPieces.pick("We sold 4821 of them in 2025"))
        assertEquals(emptyList(), ClipPieces.pick("The total was $12500 on the invoice"))
        assertEquals(emptyList(), ClipPieces.pick("The code is broken again"))
    }

    @Test fun contactDetails() = assertEquals(
        listOf("(555) 010-2030", "pat@example.com", "https://example.org/a?b=1"),
        ClipPieces.pick("Call (555) 010-2030 or write pat@example.com, see https://example.org/a?b=1."))

    @Test fun phoneFormats() {
        for (phone in listOf("555-010-2030", "+1 555 010 2030", "5550102030", "+15550102030", "555.010.2030"))
            assertEquals(listOf(phone), ClipPieces.pick("My number is $phone, thanks"), phone)
    }

    @Test fun nothingWhenThePieceIsEverything() {
        assertEquals(emptyList(), ClipPieces.pick(" pat@example.com "))
        assertEquals(emptyList(), ClipPieces.pick("https://example.org"))
        assertEquals(emptyList(), ClipPieces.pick("See you tomorrow"))
    }

    @Test fun classifierPartsAreAddedOnce() {
        val text = "Meet at 12 Main Street, call 555-010-2030"
        assertEquals(listOf("12 Main Street", "555-010-2030"), ClipPieces.pick(text, listOf(8..21, 29..40)))
    }
}
