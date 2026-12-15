package de.ergcockpit.core.dsp

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Detrended Fluctuation Analysis über die kurzen Skalen (DFA alpha-1).
 *
 * Verfahren nach Peng et al.: Mittelwert abziehen, aufsummieren (Profil), das Profil in
 * Segmente der Länge n teilen, je Segment eine Gerade abziehen und die mittlere Restschwankung
 * F(n) bilden. alpha-1 ist die Steigung von log F(n) über log n für n = 4..16.
 */
object Dfa1 {

    const val MIN_BEATS = 50
    private const val MIN_VARIANCE = 1e-9

    /**
     * Erwartungswert von alpha-1 für unkorreliertes Rauschen auf den Skalen [nMin]..[nMax].
     *
     * Für weißes Rauschen gilt bei linearer Trendbereinigung exakt F²(n) ∝ (n² − 4) / n. Die
     * Log-Log-Kurve ist bei kleinen n gekrümmt; über 4..16 ergibt die Ausgleichsgerade deshalb
     * rund 0,6 statt des asymptotischen Werts 0,5. Das betrifft jede Standard-DFA auf kurzen
     * Skalen und ist beim Lesen niedriger Werte zu bedenken.
     */
    fun whiteNoiseExpectation(nMin: Int = 4, nMax: Int = 16): Double {
        val count = nMax - nMin + 1
        val x = DoubleArray(count) { ln((nMin + it).toDouble()) }
        val y = DoubleArray(count) {
            val n = (nMin + it).toDouble()
            0.5 * ln((n * n - 4.0) / n)
        }
        return slope(x, y)
    }

    /**
     * @param rrMs bereinigte R-R-Intervalle in ms (ohne Artefakte)
     * @param nMin kleinste Segmentlänge
     * @param nMax größte Segmentlänge
     * @param smoothnessLambda Glättungsparameter der vorgeschalteten Trendbereinigung nach
     *   Tarvainen (Smoothness Priors, wie in Kubios; 500 ist dort der Standard) oder `null` für
     *   die klassische DFA ohne Vorbehandlung
     * @return alpha-1 oder `NaN`, wenn die Reihe zu kurz oder konstant ist
     */
    fun alpha1(
        rrMs: DoubleArray,
        nMin: Int = 4,
        nMax: Int = 16,
        smoothnessLambda: Double? = 500.0,
    ): Double {
        require(nMin >= 3 && nMax > nMin) { "ungültiger Skalenbereich $nMin..$nMax" }
        val size = rrMs.size
        if (size < MIN_BEATS || size < 2 * nMax) return Double.NaN

        val series = if (smoothnessLambda != null) SmoothnessPriors.detrend(rrMs, smoothnessLambda) else rrMs
        val mean = series.average()
        var variance = 0.0
        for (v in series) variance += (v - mean) * (v - mean)
        // Eine (numerisch) konstante Reihe hat keine Schwankung, die sich skalieren ließe.
        if (variance / size < MIN_VARIANCE) return Double.NaN
        val profile = DoubleArray(size)
        var sum = 0.0
        for (i in 0 until size) {
            sum += series[i] - mean
            profile[i] = sum
        }

        val count = nMax - nMin + 1
        val logN = DoubleArray(count)
        val logF = DoubleArray(count)
        for (idx in 0 until count) {
            val n = nMin + idx
            val segments = size / n
            var ssr = 0.0
            var used = 0
            for (s in 0 until segments) {
                ssr += residualSumOfSquares(profile, s * n, n)
                used++
            }
            // Bleibt am Ende ein Rest, wird zusätzlich von hinten segmentiert, damit jeder
            // Schlag in die Schätzung eingeht.
            if (size % n != 0) {
                for (s in 0 until segments) {
                    ssr += residualSumOfSquares(profile, size - (s + 1) * n, n)
                    used++
                }
            }
            val fluctuation = sqrt(ssr / (used.toDouble() * n))
            if (!(fluctuation > 0.0)) return Double.NaN
            logN[idx] = ln(n.toDouble())
            logF[idx] = ln(fluctuation)
        }
        return slope(logN, logF)
    }

    /** Summe der Quadrate der Abweichungen von der Ausgleichsgeraden im Segment. */
    private fun residualSumOfSquares(y: DoubleArray, start: Int, n: Int): Double {
        var sumX = 0.0
        var sumY = 0.0
        var sumXY = 0.0
        var sumXX = 0.0
        for (i in 0 until n) {
            val x = i.toDouble()
            val v = y[start + i]
            sumX += x
            sumY += v
            sumXY += x * v
            sumXX += x * x
        }
        val denom = n * sumXX - sumX * sumX
        val b = (n * sumXY - sumX * sumY) / denom
        val a = (sumY - b * sumX) / n
        var ssr = 0.0
        for (i in 0 until n) {
            val r = y[start + i] - (a + b * i)
            ssr += r * r
        }
        return ssr
    }

    /** Steigung der Ausgleichsgeraden y über x. */
    fun slope(x: DoubleArray, y: DoubleArray): Double {
        val n = x.size
        val mx = x.average()
        val my = y.average()
        var sxy = 0.0
        var sxx = 0.0
        for (i in 0 until n) {
            sxy += (x[i] - mx) * (y[i] - my)
            sxx += (x[i] - mx) * (x[i] - mx)
        }
        return if (sxx > 0.0) sxy / sxx else Double.NaN
    }
}

/**
 * Trendbereinigung nach Tarvainen, Ranta-aho und Karjalainen (2002).
 *
 * Der Trend ist die Lösung von (I + λ² D₂ᵀD₂)·trend = z; D₂ ist der Operator der zweiten
 * Differenz. Die Matrix ist symmetrisch, positiv definit und fünfdiagonal und wird hier mit
 * einer LDLᵀ-Zerlegung in O(N) gelöst.
 */
object SmoothnessPriors {

    /** Liefert die Reihe ohne ihren langsamen Trend (z − trend). */
    fun detrend(z: DoubleArray, lambda: Double): DoubleArray {
        val trend = trend(z, lambda)
        return DoubleArray(z.size) { z[it] - trend[it] }
    }

    fun trend(z: DoubleArray, lambda: Double): DoubleArray {
        val n = z.size
        if (n < 3) return z.copyOf()
        val l2 = lambda * lambda
        // Bänder von A = I + λ² D₂ᵀD₂: a0 Hauptdiagonale, a1 erste, a2 zweite Nebendiagonale
        val a0 = DoubleArray(n) { 1.0 }
        val a1 = DoubleArray(n - 1)
        val a2 = DoubleArray(n - 2)
        val c = doubleArrayOf(1.0, -2.0, 1.0)
        for (r in 0 until n - 2) {
            for (p in 0..2) {
                a0[r + p] += l2 * c[p] * c[p]
                if (p < 2) a1[r + p] += l2 * c[p] * c[p + 1]
            }
            a2[r] += l2 * c[0] * c[2]
        }

        // LDLᵀ: L hat Einsen auf der Diagonale und zwei Nebendiagonalen m1 (i,i-1), m2 (i,i-2)
        val d = DoubleArray(n)
        val m1 = DoubleArray(n)
        val m2 = DoubleArray(n)
        for (i in 0 until n) {
            if (i >= 2) m2[i] = a2[i - 2] / d[i - 2]
            if (i >= 1) {
                val cross = if (i >= 2) m2[i] * d[i - 2] * m1[i - 1] else 0.0
                m1[i] = (a1[i - 1] - cross) / d[i - 1]
            }
            var di = a0[i]
            if (i >= 1) di -= m1[i] * m1[i] * d[i - 1]
            if (i >= 2) di -= m2[i] * m2[i] * d[i - 2]
            d[i] = di
        }

        // Vorwärts: L·y = z
        val y = DoubleArray(n)
        for (i in 0 until n) {
            var v = z[i]
            if (i >= 1) v -= m1[i] * y[i - 1]
            if (i >= 2) v -= m2[i] * y[i - 2]
            y[i] = v
        }
        // Diagonale und rückwärts: Lᵀ·x = D⁻¹·y
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var v = y[i] / d[i]
            if (i + 1 < n) v -= m1[i + 1] * x[i + 1]
            if (i + 2 < n) v -= m2[i + 2] * x[i + 2]
            x[i] = v
        }
        return x
    }
}
