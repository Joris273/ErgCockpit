package de.ergcockpit.ride

import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.dsp.robust.AlphaMarks
import de.ergcockpit.core.dsp.robust.AlphaWindow
import de.ergcockpit.core.dsp.robust.TimedAlphaWindow
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideMarker
import de.ergcockpit.core.engine.RideSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartDataTest {

    private val t0 = 1_797_000_000_000L

    private fun sample(k: Int, timeMs: Long, alpha: Double? = null, q: Alpha1Quality? = null) =
        RideSample(timeMs, k + 1, 150, 120, 90, 8.0, k * 8.0, alpha1 = alpha, alpha1Quality = q)

    @Test
    fun `Wanduhrzeit wird auf Fahrsekunden gelegt, Pausen fallen heraus`() {
        // 10 s fahren, 60 s Pause, 10 s fahren
        val times = LongArray(20) { if (it < 10) t0 + (it + 1) * 1000L else t0 + 60_000L + (it + 1) * 1000L }
        assertEquals(0f, ChartData.rideSecond(times, t0), 1e-6f)
        assertEquals(2.5f, ChartData.rideSecond(times, t0 + 2500), 1e-6f)
        assertEquals(10f, ChartData.rideSecond(times, t0 + 10_000), 1e-6f)
        // in der Pause: an den Beginn der nächsten Fahrsekunde
        assertEquals(10f, ChartData.rideSecond(times, t0 + 40_000), 1e-6f)
        assertEquals(15f, ChartData.rideSecond(times, t0 + 75_000), 1e-6f)
        assertEquals(20f, ChartData.rideSecond(times, t0 + 999_000), 1e-6f)
    }

    @Test
    fun `vorlaeufiger Auslaeufer nur nach dem letzten finalen Wert, Marken und Einbrueche auf der Achse`() {
        val samples = (0 until 60).map { k ->
            val final = k < 40
            sample(k, t0 + (k + 1) * 1000L, if (final) 0.8 else null, if (final) Alpha1Quality.LIMITED else null)
        }
        val window = AlphaWindow(200.0, 10, 0.55, Alpha1Quality.GOOD, emptyList(), 0.0, 0.0, null, 0.95)
        val pending = listOf(TimedAlphaWindow(t0 + 30_000, window), TimedAlphaWindow(t0 + 45_000, window.copy(alpha1 = 0.6)))
        val overlay = AlphaOverlay(
            pending = pending,
            marks = AlphaMarks(listOf((t0 + 10_000)..(t0 + 20_000)), listOf(t0 + 5_000)),
            markers = listOf(RideMarker(t0 + 50_000, MarkerKind.SIGH)),
        )
        val chart = ChartData.of(samples, overlay)
        for (k in 0 until 40) assertTrue("final, kein Ausläufer bei $k", chart.alpha1Provisional[k].isNaN())
        // Sekunden 41..44 (Zeit 41–44 s): noch das erste vorläufige Fenster, ab 45 s das zweite
        assertEquals(0.55f, chart.alpha1Provisional[40], 1e-6f)
        assertEquals(0.6f, chart.alpha1Provisional[50], 1e-6f)
        assertEquals(listOf(10f..20f), chart.transients)
        assertEquals(5f, chart.extraBeats.single(), 1e-6f)
        assertEquals(50f to MarkerKind.SIGH, chart.markers.single())
    }
}
