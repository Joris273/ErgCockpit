package de.ergcockpit.core.sim

import java.util.Random
import kotlin.math.sqrt

/**
 * Erzeugt Rauschen mit einstellbarer Langzeitkorrelation (Verfahren nach Kasdin: weißes Rauschen
 * durch ein Filter mit der Übertragungsfunktion (1 − z⁻¹)^(−β/2)).
 *
 * Für die DFA gilt alpha = (1 + β) / 2: β = 0 ergibt weißes Rauschen (alpha 0,5),
 * β = 1 rosa Rauschen (alpha 1,0), β = 2 eine Zufallsbewegung (alpha 1,5).
 */
class FractionalNoise(
    private val random: Random,
    alpha: Double,
    private val taps: Int = 512,
    private val normTaps: Int = 32,
) {
    private var coefficients = coefficientsFor(alpha)
    private val history = DoubleArray(taps)
    private var position = 0

    /** Ändert die Korrelation für die folgenden Werte. */
    fun setAlpha(alpha: Double) {
        coefficients = coefficientsFor(alpha)
    }

    /** Nächster Wert; die Streuung über kurze Abschnitte ([normTaps] Werte) liegt unabhängig von alpha bei 1. */
    fun next(): Double {
        history[position] = random.nextGaussian()
        var sum = 0.0
        var idx = position
        for (k in 0 until taps) {
            sum += coefficients[k] * history[idx]
            idx = if (idx == 0) taps - 1 else idx - 1
        }
        position = (position + 1) % taps
        return sum
    }

    private fun coefficientsFor(alpha: Double): DoubleArray {
        val beta = (2.0 * alpha - 1.0).coerceIn(0.0, 2.0)
        val h = DoubleArray(taps)
        h[0] = 1.0
        for (k in 1 until taps) h[k] = h[k - 1] * (k - 1 + beta / 2.0) / k
        val norm = sqrt((0 until minOf(normTaps, taps)).sumOf { h[it] * h[it] })
        for (k in 0 until taps) h[k] /= norm
        return h
    }
}
