package de.ergcockpit.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

class RespirationEstimatorTest {

    /** R-R-Reihe mit sinusförmiger Atemmodulation. */
    private fun series(meanRr: Double, breathHz: Double, amplitude: Double, noise: Double, seconds: Double, seed: Long):
        Pair<DoubleArray, DoubleArray> {
        val r = Random(seed)
        val times = ArrayList<Double>()
        val rr = ArrayList<Double>()
        var t = 0.0
        while (t < seconds) {
            val value = meanRr + amplitude * sin(2.0 * PI * breathHz * t) + noise * r.nextGaussian()
            t += value / 1000.0
            times.add(t)
            rr.add(value)
        }
        return times.toDoubleArray() to rr.toDoubleArray()
    }

    @Test
    fun `erkennt 15 Atemzuege je Minute in Ruhe`() {
        val (t, rr) = series(meanRr = 800.0, breathHz = 0.25, amplitude = 40.0, noise = 8.0, seconds = 60.0, seed = 1)
        assertEquals(15.0, RespirationEstimator.estimate(t, rr)!!, 1.0)
    }

    @Test
    fun `erkennt 30 Atemzuege je Minute unter Belastung`() {
        val (t, rr) = series(meanRr = 420.0, breathHz = 0.5, amplitude = 6.0, noise = 1.5, seconds = 60.0, seed = 2)
        assertEquals(30.0, RespirationEstimator.estimate(t, rr)!!, 1.5)
    }

    @Test
    fun `mehrere Frequenzen werden getroffen`() {
        for (bpm in listOf(12.0, 18.0, 24.0, 36.0)) {
            val (t, rr) = series(450.0, bpm / 60.0, 10.0, 2.0, 60.0, seed = bpm.toLong())
            val estimate = RespirationEstimator.estimate(t, rr)
            assertNotNull("bei $bpm/min", estimate)
            assertEquals(bpm, estimate!!, 1.5)
        }
    }

    @Test
    fun `reines Rauschen liefert in aller Regel keinen Wert`() {
        val results = (1L..20L).map { seed ->
            val (t, rr) = series(450.0, 0.3, amplitude = 0.0, noise = 5.0, seconds = 60.0, seed = seed)
            RespirationEstimator.estimate(t, rr)
        }
        assertTrue("Rauschen ergab ${results.count { it != null }} Werte", results.count { it == null } >= 18)
    }

    @Test
    fun `zu kurze Reihe liefert keinen Wert`() {
        val (t, rr) = series(500.0, 0.25, 20.0, 2.0, seconds = 12.0, seed = 3)
        assertNull(RespirationEstimator.estimate(t, rr))
    }
}
