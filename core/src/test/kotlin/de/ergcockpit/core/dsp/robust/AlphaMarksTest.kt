package de.ergcockpit.core.dsp.robust

import org.junit.Assert.assertEquals
import org.junit.Test

class AlphaMarksTest {

    @Test
    fun `Episoden und Extraschlag-Gruppen werden zusammengefasst`() {
        val n = 12
        val rr = DoubleArray(n) { 600.0 }
        val wall = LongArray(n) { 1000L + 600L * (it + 1) }
        val art = BooleanArray(n).also { it[2] = true; it[3] = true; it[9] = true }
        val trans = BooleanArray(n).also { for (i in 5..7) it[i] = true; it[11] = true }
        val marks = AlphaMarks.of(art, trans, wall, rr)
        assertEquals(listOf((wall[5] - 600)..wall[7], (wall[11] - 600)..wall[11]), marks.transients)
        assertEquals(listOf(wall[2], wall[9]), marks.extraBeats)
    }

    @Test
    fun `nur die ersten n Eintraege zaehlen`() {
        val marks = AlphaMarks.of(BooleanArray(8) { it == 6 }, BooleanArray(8), LongArray(8) { it.toLong() }, DoubleArray(8), n = 5)
        assertEquals(AlphaMarks.EMPTY, marks)
    }
}
