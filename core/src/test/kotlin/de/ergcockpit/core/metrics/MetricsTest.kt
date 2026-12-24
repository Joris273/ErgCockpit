package de.ergcockpit.core.metrics

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.DfaBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class MetricsTest {

    @Test
    fun `konstante Leistung - NP gleich Durchschnitt, eine Stunde an der FTP sind 100 TSS`() {
        val m = PowerMetrics(ftpW = 250)
        repeat(3600) { m.add(250.0) }
        assertEquals(250.0, m.avgPowerW!!, 1e-9)
        assertEquals(250.0, m.normalizedPowerW!!, 1e-6)
        assertEquals(1.0, m.intensityFactor!!, 1e-9)
        assertEquals(100.0, m.tss!!, 1e-6)
        assertEquals(900.0, m.workKj, 1e-9)
    }

    @Test
    fun `wechselnde Leistung - NP liegt ueber dem Durchschnitt`() {
        val m = PowerMetrics(ftpW = 250)
        repeat(20) {
            repeat(120) { m.add(350.0) }
            repeat(120) { m.add(100.0) }
        }
        assertEquals(225.0, m.avgPowerW!!, 1e-9)
        val np = m.normalizedPowerW!!
        assertTrue("NP $np", np > 260.0 && np < 300.0)
        assertEquals(350.0, m.maxPowerW, 0.0)
    }

    @Test
    fun `NP erst nach 30 Sekunden mit Messwert, fehlende Werte zaehlen nicht (Befund M1)`() {
        val m = PowerMetrics(ftpW = 200)
        repeat(29) { m.add(200.0) }
        assertNull(m.normalizedPowerW)
        assertNull(m.tss)
        m.add(null)
        m.add(Double.NaN)
        assertNull(m.normalizedPowerW)
        assertEquals(29, m.seconds)
        assertEquals(200.0, m.avgPowerW!!, 1e-9)
        m.add(200.0)
        assertNotNull(m.normalizedPowerW)
        // gemeldete 0 W zählen dagegen mit
        m.add(0.0)
        assertEquals(200.0 * 30 / 31, m.avgPowerW!!, 1e-9)
        assertEquals(6.0, m.workKj, 1e-9) // 30 × 200 J; die 0-W-Sekunde zählt, trägt aber keine Arbeit bei
    }

    @Test
    fun `Luecke senkt den Schnitt nicht`() {
        val m = PowerMetrics(ftpW = 250)
        repeat(270) { m.add(150.0) }
        repeat(60) { m.add(null) }
        repeat(270) { m.add(150.0) }
        assertEquals(150.0, m.avgPowerW!!, 1e-9)
        assertEquals(150.0, m.normalizedPowerW!!, 1e-9)
        assertEquals(PowerMetrics.trainingStress(540, 150.0, 250)!!, m.tss!!, 1e-9)
    }

    @Test
    fun `gleitender Mittelwert`() {
        val r = RollingMean(3)
        assertNull(r.mean)
        r.add(3.0); r.add(6.0)
        assertEquals(4.5, r.mean!!, 1e-12)
        assertEquals(6.0, r.add(9.0), 1e-12)
        assertEquals(8.0, r.add(9.0), 1e-12)
        assertTrue(r.isFull)
    }

    @Test
    fun `Entkopplung - steigende HF bei gleicher Leistung ergibt positive Prozent`() {
        val power = DoubleArray(3600) { 200.0 }
        val flat = DoubleArray(3600) { 140.0 }
        assertEquals(0.0, Decoupling.percent(power, flat)!!, 1e-9)

        val drift = DoubleArray(3600) { if (it < 1800) 140.0 else 147.0 }
        assertEquals((1.0 - 140.0 / 147.0) * 100.0, Decoupling.percent(power, drift)!!, 1e-9)

        val gaps = drift.copyOf().also { for (i in 100 until 130) it[i] = 0.0 }
        assertNotNull(Decoupling.percent(power, gaps))
        assertNull("unter 10 min kein Wert", Decoupling.percent(DoubleArray(500) { 200.0 }, DoubleArray(500) { 140.0 }))
    }

    @Test
    fun `Schwellenregression liest VT1 bei 0,75 ab`() {
        // Synthetische Fahrt mit steigender Belastung: alpha1 fällt linear mit HF und Leistung, dazu etwas Streuung.
        val r = Random(1)
        val points = ArrayList<DfaPoint>()
        for (hr in 110..175) {
            val alpha = 1.25 - (hr - 110) * 0.0125 + 0.02 * r.nextGaussian() // 0,75 bei 150 bpm
            val power = 100.0 + (hr - 110) * 3.0 // 150 bpm entsprechen 220 W
            points.add(DfaPoint(hr.toDouble(), power, alpha))
        }
        val estimate = ThresholdRegression.estimate(points)!!
        assertEquals(150.0, estimate.hrAtVt1!!, 2.0)
        assertEquals(220.0, estimate.powerAtVt1!!, 6.0)
        assertEquals(170.0, estimate.hrAtVt2!!, 3.0)
        assertTrue(estimate.hrLine!!.r2 > 0.9)
        assertTrue(estimate.hrLine!!.slope < 0.0)
        assertTrue(estimate.points < points.size) // nur der Übergangsbereich geht ein
    }

    @Test
    fun `Regression verweigert bei zu wenig Punkten, zu kleiner Spanne oder steigender Geraden`() {
        assertNull(ThresholdRegression.estimate(emptyList()))
        assertNull(ThresholdRegression.estimate(List(5) { DfaPoint(140.0 + it, 200.0 + it, 0.9 - it * 0.05) }))
        assertNull(ThresholdRegression.estimate(List(30) { DfaPoint(140.0 + it, 200.0 + it, 0.80 + it * 0.001) }))
        val rising = List(30) { DfaPoint(120.0 + it, 150.0 + 2 * it, 0.55 + it * 0.014) }
        assertNull(ThresholdRegression.estimate(rising))
    }

    @Test
    fun `Regression verweigert ohne klaren Zusammenhang und nennt den Grund`() {
        // lockere Fahrt: α1 streut unabhängig von der Belastung, die Gerade fällt nur zufällig leicht
        val r = Random(3)
        val cloud = List(120) { DfaPoint(105.0 + it % 12, 180.0 + it % 12, 0.72 - 0.002 * (it % 12) + 0.08 * r.nextGaussian()) }
        assertTrue(ThresholdRegression.fit(cloud.map { it.hr }, cloud.map { it.alpha1 })!!.r2 < 0.1)
        val none = ThresholdRegression.evaluate(cloud)
        assertNull(none.estimate)
        assertEquals(ThresholdIssue.NO_CLEAR_RELATION, none.issue)
        assertEquals(ThresholdIssue.TOO_FEW_POINTS, ThresholdRegression.evaluate(emptyList()).issue)
        assertEquals(ThresholdIssue.SPAN_TOO_SMALL, ThresholdRegression.evaluate(List(30) { DfaPoint(140.0 + it, 200.0 + it, 0.80 + it * 0.001) }).issue)
    }

    @Test
    fun `Zonenzuordnung fuer Leistung, HF und DFA`() {
        val athlete = AthleteProfile(ftpW = 200, lthr = 160)
        assertEquals(1, athlete.powerZone(100.0))
        assertEquals(2, athlete.powerZone(150.0))
        assertEquals(3, athlete.powerZone(170.0))
        assertEquals(4, athlete.powerZone(200.0))
        assertEquals(5, athlete.powerZone(230.0))
        assertEquals(6, athlete.powerZone(290.0))
        assertEquals(7, athlete.powerZone(400.0))

        assertEquals(1, athlete.hrZone(120.0))
        assertEquals(2, athlete.hrZone(140.0))
        assertEquals(7, athlete.hrZone(175.0))
        val custom = athlete.copy(hrZoneUpperBpm = listOf(120, 140, 155, 165, 999))
        assertEquals(3, custom.hrZone(150.0))
        assertEquals(5, custom.hrZone(190.0))
        assertEquals(83.0, athlete.systemMassKg, 1e-9)

        assertEquals(DfaBand.AEROBIC, DfaBand.of(1.1))
        assertEquals(DfaBand.TRANSITION, DfaBand.of(0.8))
        assertEquals(DfaBand.THRESHOLD, DfaBand.of(0.6))
        assertEquals(DfaBand.SEVERE, DfaBand.of(0.4))
    }
}
