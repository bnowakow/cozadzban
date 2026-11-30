// SPDX-License-Identifier: GPL-3.0-or-later

package pl.bnowakowski.cozadzban.article

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DzbanNameTest {
    @Test
    fun `normalizes name casing and whitespace`() {
        assertEquals("Jan Kowalski", "  jan   kowalski ".normalizeDzbanName())
        assertEquals("Łukasz Nowak-Kowalski", "ŁUKASZ NOWAK-KOWALSKI".normalizeDzbanName())
        assertEquals("Jan Kowalski", "jAN Kowalski".normalizeDzbanName())
        assertNull("   ".normalizeDzbanName())
    }

    @Test
    fun `preserves conventional mixed case`() {
        assertEquals("Jan McDonald", "jan McDonald".normalizeDzbanName())
        assertEquals("van der Meer", "van der Meer".normalizeDzbanName())
    }
}
