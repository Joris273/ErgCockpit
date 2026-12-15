package de.ergcockpit.core.dsp

import de.ergcockpit.core.sim.FractionalNoise
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class Dfa1Test {

    private fun white(n: Int, seed: Long, mean: Double = 420.0, sd: Double = 8.0): DoubleArray {
        val r = Random(seed)
        return DoubleArray(n) { mean + sd * r.nextGaussian() }
    }

    private fun brownian(n: Int, seed: Long): DoubleArray {
        val r = Random(seed)
        var level = 600.0
        return DoubleArray(n) {
            level += 2.0 * r.nextGaussian()
            level
        }
    }

    private fun fractional(n: Int, seed: Long, alpha: Double): DoubleArray {
        val noise = FractionalNoise(Random(seed), alpha)
        repeat(1024) { noise.next() } // Einschwingen des Filters
        return DoubleArray(n) { 500.0 + 6.0 * noise.next() }
    }

    @Test
    fun `unkorreliertes Rauschen liefert etwa 0,5 - genau den theoretischen Wert der kurzen Skalen`() {
        // Auf den Skalen 4..16 liegt der exakte Erwartungswert der DFA für weißes Rauschen bei
        // rund 0,6 (Krümmung der Fluktuationsfunktion bei kleinen n), asymptotisch bei 0,5.
        val expected = Dfa1.whiteNoiseExpectation()
        assertTrue("Erwartungswert $expected", expected in 0.57..0.63)
        assertEquals(0.5, Dfa1.whiteNoiseExpectation(64, 512), 0.01)

        val classic = Dfa1.alpha1(white(8000, 1), smoothnessLambda = null)
        assertEquals(expected, classic, 0.03)
        assertEquals(0.5, classic, 0.13)
        val kubiosLike = Dfa1.alpha1(white(8000, 1))
        assertEquals(expected, kubiosLike, 0.03)

        // Auf langen Skalen nähert sich derselbe Algorithmus dem Lehrbuchwert 0,5.
        assertEquals(0.5, Dfa1.alpha1(white(60000, 1), nMin = 64, nMax = 512, smoothnessLambda = null), 0.04)
    }

    @Test
    fun `auch im 2-Minuten-Fenster trifft weisses Rauschen im Mittel den Erwartungswert`() {
        val values = (1L..60L).map { Dfa1.alpha1(white(260, it)) }
        assertTrue(values.all { it.isFinite() })
        assertEquals(Dfa1.whiteNoiseExpectation(), values.average(), 0.05)
        assertTrue("Streuung im kurzen Fenster bleibt begrenzt", values.all { it in 0.25..0.95 })
    }

    @Test
    fun `stark korreliertes Signal liefert deutlich ueber 1,0`() {
        val classic = Dfa1.alpha1(brownian(4000, 2), smoothnessLambda = null)
        assertEquals(1.5, classic, 0.12)
        val kubiosLike = Dfa1.alpha1(brownian(4000, 2))
        assertTrue("mit Trendbereinigung weiter klar über 1,0 (war $kubiosLike)", kubiosLike > 1.2)
    }

    @Test
    fun `rosa Rauschen liefert etwa 1,0`() {
        val alpha = Dfa1.alpha1(fractional(4000, 3, 1.0), smoothnessLambda = null)
        assertEquals(1.0, alpha, 0.12)
    }

    @Test
    fun `Schaetzung folgt der vorgegebenen Korrelation monoton`() {
        val targets = listOf(0.5, 0.75, 1.0, 1.25)
        val estimates = targets.map { target ->
            (1L..6L).map { Dfa1.alpha1(fractional(3000, 10 + it, target), smoothnessLambda = null) }.average()
        }
        for (i in targets.indices) {
            assertEquals("Ziel ${targets[i]}", targets[i], estimates[i], 0.13)
            if (i > 0) assertTrue(estimates[i] > estimates[i - 1] + 0.1)
        }
    }

    @Test
    fun `antikorreliertes Signal liegt klar unter 0,5`() {
        val w = white(4001, 4)
        val diff = DoubleArray(4000) { 500.0 + (w[it + 1] - w[it]) }
        assertTrue(Dfa1.alpha1(diff, smoothnessLambda = null) < 0.3)
    }

    @Test
    fun `Skalierung und Versatz aendern das Ergebnis nicht`() {
        val base = fractional(1500, 5, 0.9)
        val scaled = DoubleArray(base.size) { 3.0 * base[it] + 250.0 }
        assertEquals(Dfa1.alpha1(base), Dfa1.alpha1(scaled), 1e-9)
    }

    @Test
    fun `zu kurze oder konstante Reihen liefern NaN`() {
        assertTrue(Dfa1.alpha1(white(30, 6)).isNaN())
        assertTrue(Dfa1.alpha1(DoubleArray(300) { 500.0 }).isNaN())
    }

    @Test
    fun `langsamer Trend verfaelscht nur ohne Trendbereinigung`() {
        // Weißes Rauschen auf einer langsamen HF-Drift: die klassische DFA wird nach oben gezogen.
        val noise = white(600, 7, mean = 0.0, sd = 4.0)
        val drift = DoubleArray(600) { 500.0 + 60.0 * sin(2.0 * PI * it / 600.0) + noise[it] }
        val classic = Dfa1.alpha1(drift, smoothnessLambda = null)
        val detrended = Dfa1.alpha1(drift)
        assertTrue("klassisch $classic, bereinigt $detrended", detrended < classic)
        assertEquals(Dfa1.whiteNoiseExpectation(), detrended, 0.12)
    }

    @Test
    fun `Smoothness Priors lassen eine Gerade verschwinden und erhalten schnelles Rauschen`() {
        val line = DoubleArray(300) { 400.0 + 0.7 * it }
        assertTrue(SmoothnessPriors.detrend(line, 500.0).all { abs(it) < 1e-6 })

        val noise = white(600, 8, mean = 0.0, sd = 5.0)
        val slow = DoubleArray(600) { 80.0 * sin(2.0 * PI * it / 400.0) }
        val mixed = DoubleArray(600) { 500.0 + slow[it] + noise[it] }
        val residual = SmoothnessPriors.detrend(mixed, 500.0)
        var error = 0.0
        var energy = 0.0
        for (i in 50 until 550) {
            error += (residual[i] - noise[i]) * (residual[i] - noise[i])
            energy += noise[i] * noise[i]
        }
        assertTrue("Rest entspricht dem Rauschen (Fehleranteil ${error / energy})", error / energy < 0.15)
    }

    @Test
    fun `Trendloesung erfuellt das Gleichungssystem`() {
        // Gegenprobe der fünfdiagonalen Zerlegung: (I + λ² D₂ᵀD₂)·trend muss z ergeben.
        val z = white(64, 9)
        val lambda = 30.0
        val t = SmoothnessPriors.trend(z, lambda)
        val n = z.size
        val d2 = DoubleArray(n - 2) { t[it] - 2 * t[it + 1] + t[it + 2] }
        for (i in 0 until n) {
            var v = t[i]
            if (i <= n - 3) v += lambda * lambda * d2[i]
            if (i in 1..n - 2) v += lambda * lambda * -2.0 * d2[i - 1]
            if (i >= 2) v += lambda * lambda * d2[i - 2]
            assertEquals(z[i], v, 1e-6)
        }
    }
}
