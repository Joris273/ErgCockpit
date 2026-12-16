package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.WorkoutStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntervalSeriesTest {

    private fun s(d: Int, pct: Double) = WorkoutStep("s", d, PowerSpec.PercentFtp(pct))

    @Test
    fun `zwei Serien 30-15 mit Pause dazwischen werden getrennt erkannt`() {
        val steps = ArrayList<WorkoutStep>()
        steps += s(600, 55.0)
        repeat(2) {
            repeat(8) { steps += s(30, 120.0); steps += s(15, 45.0) }
            steps += s(300, 50.0)
        }
        val index = SeriesIndex(steps, 290)
        assertNull(index.positionOf(0))
        val first = index.positionOf(1)!!
        assertTrue(first.isFirstWork)
        assertEquals(8, first.series.reps)
        assertEquals(8, index.positionOf(15)!!.number)
        assertTrue(index.positionOf(15)!!.isLastWork)
        // Pause gehört zur Wiederholung davor
        assertEquals(3, index.positionOf(6)!!.number)
        assertTrue(!index.positionOf(6)!!.isWork)
        assertNull(index.positionOf(17))
        val second = index.positionOf(18)!!
        assertTrue(second.isFirstWork && second.series !== first.series)
    }

    @Test
    fun `Arbeit ist die haertere Haelfte, auch wenn die Serie mit der Pause beginnt`() {
        val steps = listOf(s(60, 40.0), s(120, 100.0), s(60, 40.0), s(120, 100.0), s(60, 40.0), s(120, 100.0))
        val index = SeriesIndex(steps, 250)
        assertEquals(listOf(1, 3, 5), index.positionOf(1)!!.series.workIndexes)
        assertEquals(1, index.positionOf(0)!!.number)
    }

    @Test
    fun `gleichmaessige oder einmalige Abschnitte sind keine Serie`() {
        assertNull(SeriesIndex(listOf(s(600, 60.0), s(600, 60.0), s(600, 60.0)), 250).positionOf(1))
        assertNull(SeriesIndex(listOf(s(300, 50.0), s(240, 105.0), s(120, 50.0), s(300, 60.0)), 250).positionOf(1))
    }
}
