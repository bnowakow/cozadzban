// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 https://bnowakowski.pl

package pl.bnowakowski.cozadzban.facebookimport

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FacebookDzbanNameTest {
    @Test
    fun `reads an unquoted name through the end of its line`() {
        assertEquals("Jan Kowalski", parseFacebookDzbanName("co za dzban=Jan Kowalski\nRead the article"))
        assertEquals("Jan", parseFacebookDzbanName("co za dzban\nDZBAN=Jan "))
    }

    @Test
    fun `quotes allow text to follow the name on the same line`() {
        assertEquals("Jan Kowalski", parseFacebookDzbanName("""co za dzban, dzban="Jan Kowalski" — read this"""))
        assertEquals("Jan Kowalski", parseFacebookDzbanName("dzban=„Jan Kowalski” — read this"))
    }

    @Test
    fun `uses the first valid assignment`() {
        assertEquals("Jan", parseFacebookDzbanName("dzban=Jan\ndzban=Anna"))
        assertEquals("Anna", parseFacebookDzbanName("dzban=\"unclosed dzban=\"Anna\""))
        assertEquals("Anna", parseFacebookDzbanName("dzban=\ndzban=Anna"))
    }

    @Test
    fun `ignores missing names and unrelated substrings`() {
        assertNull(parseFacebookDzbanName("co za dzban"))
        assertNull(parseFacebookDzbanName("dzban=\"\"\ndzban=\"missing closing quote"))
        assertNull(parseFacebookDzbanName("antydzban=Jan\nhttps://example.com/?dzban=Jan"))
    }
}
