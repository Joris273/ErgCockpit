package de.ergcockpit.core.engine

import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.dsp.robust.AlphaWindow
import de.ergcockpit.core.dsp.robust.QualityReason
import de.ergcockpit.core.dsp.robust.TimedAlphaWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Atemdominierte Fenster zählen in keiner Schwellenschätzung; starke Dominanz macht einen Bereich „nicht aussagekräftig“. */
class AlphaSecondsTest {

    private fun samples(n: Int) = List(n) {
        RideSample(timeMs = 1000L * (it + 1), elapsedS = it + 1, powerW = 150, heartRate = 120, cadence = 90, speedMs = 8.0, distanceM = 8.0 * it)
    }

    /** ein Fenster je 5 s mit dem Grund aus [reason] (Argument: Sekunde) */
    private fun windows(n: Int, alpha: Double = 0.8, reason: (Int) -> QualityReason?) = (5..n step 5).map { s ->
        val r = listOfNotNull(reason(s))
        TimedAlphaWindow(
            1000L * s,
            AlphaWindow(
                tEndS = s.toDouble(), alpha1 = alpha, quality = if (r.isEmpty()) Alpha1Quality.GOOD else Alpha1Quality.LIMITED,
                artifactPct = 0.0, excludedPct = 0.0, rhythm = null, r2 = 0.95, reasons = r, lastBeat = s,
            ),
        )
    }

    @Test
    fun `Abschnitte mit Atemdominanz fallen aus den Punkten heraus und werden gezaehlt`() {
        val a = AlphaSeconds(samples(300), windows(300) { if (it <= 150) QualityReason.RhythmDominates(2.8) else null })
        assertEquals(5, a.rhythmSkipped)
        assertEquals(5, a.points.size)
        assertEquals(0.8, a.points.first().alpha1, 1e-9)
        assertEquals(120.0, a.points.first().hr, 1e-9)
    }

    @Test
    fun `andere Einschraenkungen zaehlen weiter mit`() {
        val a = AlphaSeconds(samples(300), windows(300) { QualityReason.NonlinearFit })
        assertEquals(0, a.rhythmSkipped)
        assertEquals(10, a.points.size)
    }

    @Test
    fun `nicht aussagekraeftig nur bei starker Dominanz in mindestens der Haelfte der Zeit`() {
        val a = AlphaSeconds(samples(300), windows(300) { QualityReason.RhythmDominates(2.8, unreliable = it <= 100) })
        assertTrue(a.unreliable(0, 100))
        assertFalse(a.unreliable(150, 300))
        assertFalse("ein Drittel der Fahrt", a.unreliable())
        assertFalse("ohne α1 kein Urteil", AlphaSeconds(samples(60), emptyList()).unreliable())
    }
}
