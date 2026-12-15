package de.ergcockpit.core.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HrSpikeFilterTest {

    @Test
    fun `normale Werte laufen unveraendert durch`() {
        val filter = HrSpikeFilter()
        for (bpm in 100..160) {
            val r = filter.accept(bpm)
            assertEquals(bpm.toDouble(), r.bpm!!, 0.0)
            assertFalse(r.rejected)
        }
        assertEquals(0, filter.rejectedCount)
    }

    @Test
    fun `Einzelspike wird durch den letzten gueltigen Wert ersetzt`() {
        val filter = HrSpikeFilter()
        repeat(10) { filter.accept(140) }
        val spike = filter.accept(200)
        assertTrue(spike.rejected)
        assertEquals(140.0, spike.bpm!!, 0.0)
        val after = filter.accept(141)
        assertFalse(after.rejected)
        assertEquals(141.0, after.bpm!!, 0.0)
    }

    @Test
    fun `Werte ausserhalb des physiologischen Bereichs werden verworfen`() {
        val filter = HrSpikeFilter()
        repeat(5) { filter.accept(120) }
        assertTrue(filter.accept(0).rejected)
        assertTrue(filter.accept(255).rejected)
        assertEquals(120.0, filter.accept(121).bpm!!, 1.0)
    }

    @Test
    fun `anhaltender neuer Pegel wird nach der Wartezeit uebernommen`() {
        val filter = HrSpikeFilter(rebaselineAfter = 8)
        repeat(10) { filter.accept(120) }
        val results = (1..12).map { filter.accept(165) }
        assertTrue(results.take(7).all { it.rejected && it.bpm == 120.0 })
        assertFalse(results[7].rejected)
        assertEquals(165.0, results.last().bpm!!, 0.0)
    }

    @Test
    fun `springendes Rauschen wird nie als neuer Pegel uebernommen`() {
        val filter = HrSpikeFilter()
        repeat(10) { filter.accept(120) }
        val noise = listOf(180, 60, 200, 45, 190, 70, 210, 50, 185, 65, 205, 55)
        // Der Halt läuft nach einigen Sekunden aus; dann liefert der Filter keinen Wert mehr.
        assertTrue(noise.map { filter.accept(it) }.all { it.rejected && (it.bpm == null || it.bpm == 120.0) })
    }

    @Test
    fun `kurze Luecke wird gehalten, lange Luecke liefert keinen Wert`() {
        val filter = HrSpikeFilter(holdSeconds = 5, rebaselineAfter = 8)
        repeat(10) { filter.accept(130) }
        assertEquals(130.0, filter.accept(null).bpm!!, 0.0)
        repeat(20) { filter.accept(null) }
        assertNull(filter.accept(null).bpm)
        // Nach der Lücke darf die HF weiter gewandert sein.
        val back = filter.accept(150)
        assertFalse(back.rejected)
    }

    @Test
    fun `R-R-Verdacht halbiert die zulaessige Abweichung`() {
        val filter = HrSpikeFilter(maxJumpBpm = 12.0)
        repeat(10) { filter.accept(140) }
        assertFalse(filter.accept(149).rejected)
        repeat(5) { filter.accept(140) }
        assertTrue(filter.accept(149, rrSuspect = true).rejected)
    }

    @Test
    fun `zuegiger echter Anstieg wird nicht verworfen`() {
        val filter = HrSpikeFilter()
        var bpm = 100
        repeat(40) {
            bpm += 2
            assertFalse("bei $bpm", filter.accept(bpm).rejected)
        }
    }
}
