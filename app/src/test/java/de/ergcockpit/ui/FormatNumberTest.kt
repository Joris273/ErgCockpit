package de.ergcockpit.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatNumberTest {

    @Test
    fun `unendliche Werte zeigen den Platzhalter (Befund N3)`() {
        assertEquals("–", formatNumber(Double.POSITIVE_INFINITY, 2))
        assertEquals("–", formatNumber(Double.NEGATIVE_INFINITY))
        assertEquals("–", formatNumber(Double.NaN))
        assertEquals("–", formatNumber(null))
        assertEquals("0,85", formatNumber(0.85, 2))
    }
}
