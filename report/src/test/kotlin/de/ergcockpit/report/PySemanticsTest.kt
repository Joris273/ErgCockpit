package de.ergcockpit.report

import de.ergcockpit.dyn.Py
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Einzelfälle der Python-Semantik, deren Werte von Hand aus CPython 3.12 hergeleitet sind. */
class PySemanticsTest {

    @Test
    fun sumOfFloatsIsCompensatedLikeCPython312() {
        // Python 3.12: sum([0.1]*10) == 1.0; eine naive Summe ergäbe 0.9999999999999999.
        assertEquals(1.0, List(10) { 0.1 }.sumPy(), 0.0)
    }

    @Test
    fun roundIsHalfEvenOnExactBinaryValue() {
        assertEquals(2L, Py.round(2.5))
        assertEquals(-2L, Py.round(-2.5))
        assertEquals(0.12, Py.round(0.125, 2), 0.0)
    }

    @Test
    fun fixedFormatUsesExactBinaryValue() {
        // f"{2.675:.2f}" == "2.67", weil 2.675 binär knapp darunter liegt.
        assertEquals("2.67", Py.fixed(2.675, 2))
        assertEquals("-0.0", Py.fixed(-0.0, 1))
    }

    @Test
    fun formatDurationMatchesPython() {
        assertEquals("1:15h", RPy.formatDuration(4500.0))
        // Python zeigt nur ganze Minuten: 45 s werden zu "0min" (bewusst 1:1 übernommen).
        assertEquals("0min", RPy.formatDuration(45))
        assertEquals("12min", RPy.formatDuration(750))
        assertEquals("0min", RPy.formatDuration(0))
        assertEquals("0min", RPy.formatDuration(-5))
    }

    @Test
    fun formatTimeOffsetMatchesPython() {
        assertEquals("1:01:40", RPy.formatTimeOffset(3700))
        assertEquals("01:05", RPy.formatTimeOffset(65))
        assertEquals("00:00", RPy.formatTimeOffset(-1))
        assertEquals("00:00", RPy.formatTimeOffset(null))
    }

    @Test
    fun speedToPaceRoundsAndRejectsZero() {
        assertEquals(300L, Analysis.speedToPace(3.33))
        assertNull(Analysis.speedToPace(0))
        assertNull(Analysis.speedToPace(null))
    }

    @Test
    fun fmtNumberRendersNonFiniteAsEmpty() {
        assertEquals("-", Analysis.fmtNumber(Double.NaN, ".1f"))
        assertEquals("-", Analysis.fmtNumber(Double.POSITIVE_INFINITY, ".1f"))
        assertEquals("-", Analysis.fmtNumber(null, ".1f"))
    }

    @Test
    fun safeCastRejectsBoolAndNonIntegerStrings() {
        // int("3.5") wirft in Python, daher None; bool zählt bei safe_cast nicht.
        assertNull(Analysis.safeCastInt("3.5"))
        assertNull(Analysis.safeCastInt(true))
        assertEquals(42L, Analysis.safeCastInt("42"))
        assertEquals(3.5, Analysis.safeCastFloat("3.5")!!, 0.0)
        assertNull(Analysis.safeCastFloat(Double.NaN))
    }

    @Test
    fun stdevIsSampleStdevAndNullForFewValues() {
        assertNull(stdev(listOf(1.0)))
        assertNull(mean(emptyList()))
        // Stichprobe 1,2,3,4: Varianz 5/3, Wurzel daraus.
        assertEquals(Math.sqrt(5.0 / 3.0), stdev(listOf(1.0, 2.0, 3.0, 4.0))!!, 1e-15)
    }

    @Test
    fun zoneBoundsAcceptListFormFromJson() {
        val bounds = zoneBoundsOf(mapOf("Z1" to listOf(0.0, 143.0, null), "Z2" to ZoneBound(143.0, null, "Erholung")))
        assertEquals(ZoneBound(0.0, 143.0, null), bounds["Z1"])
        assertEquals(ZoneBound(143.0, null, "Erholung"), bounds["Z2"])
    }
}
