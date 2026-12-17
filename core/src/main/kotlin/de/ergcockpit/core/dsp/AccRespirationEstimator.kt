package de.ergcockpit.core.dsp

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Atemfrequenz aus der Brustkorbbewegung (Beschleunigungssensor des Brustgurts).
 *
 * Anders als die Schätzung aus der respiratorischen Sinusarrhythmie hängt das Signal nicht am Herzschlag-Takt und
 * nicht an der Atemtiefe des Vagus: Der Brustkorb hebt und senkt sich bei jedem Atemzug, der Gurt kippt mit und
 * misst das als langsame Änderung der Schwerkraftrichtung (typisch 10–30 mG).
 *
 * Ablauf (am echten H10 im Sitzen gegen Mitzählen geprüft, 17.12.2026: Abweichung unter 0,5 Atemzügen je Minute):
 * 1. Treten ausblenden: gleitender Mittelwert über genau eine Kurbelumdrehung löscht Kurbel- und Pedalfrequenz samt
 *    Oberwellen (ohne Trittfrequenz: 1 s).
 * 2. Lagesprünge finden (Oberkörper umsetzen, zur Seite lehnen: über 50 mG Richtungsänderung je Sekunde) und ±2 s
 *    darum ausblenden. Solche Sprünge sind zehnmal größer als die Atembewegung und erzeugten in der früheren
 *    Spektralschätzung eine Scheinspitze am unteren Bandrand.
 * 3. In jedem ruhigen Abschnitt (mindestens 10 s) die Lage entfernen (gleitender Mittelwert über 12 s).
 * 4. Autokorrelation über alle Abschnitte und Achsen: die erste deutliche Wiederholung ist die Dauer eines Atemzugs.
 *    Eine kräftige Oberwelle (flacher, nicht sinusförmiger Atemzug) täuscht so keine doppelte Frequenz vor, weil sich
 *    der Verlauf erst nach einem ganzen Atemzug wiederholt.
 */
object AccRespirationEstimator {

    /** Raster, auf das die Rohwerte gemittelt werden */
    const val GRID_HZ = 10.0

    private const val MIN_SPAN_S = 30.0

    /** Suchbereich: 1,2 s (50/min) bis 10 s (6/min, ausschließlich) je Atemzug, in Rasterschritten */
    private const val MIN_LAG = 12
    private const val MAX_LAG = 100

    private const val JUMP_MG = 50.0
    private const val JUMP_SPAN = 10
    private const val JUMP_GUARD = 20
    private const val MIN_SEGMENT = 100
    private const val TREND_HALF = 60
    private const val EDGE_TRIM = 30

    /** Anteil des Fensters, der ruhig sein muss */
    private const val MIN_COVERAGE = 0.5

    /** Mindestzahl ganzer Atemzüge in den ruhigen Abschnitten */
    private const val MIN_CYCLES = 4.0

    private const val MIN_CORRELATION = 0.3
    private const val MIN_PROMINENCE = 0.3

    /**
     * Eine frühere Wiederholung zählt, wenn sie mindestens halb so ausgeprägt ist wie die stärkste. Strenger (0,75)
     * landete am echten Gurt öfter bei der doppelten Atemdauer, also der halben Frequenz.
     */
    private const val NEAR_MAX = 0.5

    /** Oktavprüfung: Mindestkorrelation bei der halben Dauer, absolut und im Verhältnis zur gefundenen */
    private const val HALF_MIN_CORRELATION = 0.15
    private const val HALF_RATIO = 0.4

    /**
     * @param x Beschleunigung je Achse in mG auf dem Raster [GRID_HZ] (gleich lang)
     * @param cadenceRpm aktuelle Trittfrequenz; bestimmt das Filter gegen die Tretbewegung
     * @return Atemzüge je Minute oder `null` ohne klare, regelmäßige Atembewegung
     */
    fun estimate(x: DoubleArray, y: DoubleArray, z: DoubleArray, cadenceRpm: Double? = null): Double? {
        val n = min(x.size, min(y.size, z.size))
        if (n / GRID_HZ < MIN_SPAN_S) return null

        // Eine Kurbelumdrehung in Rasterschritten (gebrochen, z. B. 6,67 bei 90 rpm). Zweimal angewandt: tiefere,
        // breitere Kerben bei Kurbel- und Pedalfrequenz, verzeiht Schwankungen der Trittfrequenz um einige rpm.
        val width = if (cadenceRpm != null && cadenceRpm > 20.0) {
            max(2.0, 60.0 * GRID_HZ / cadenceRpm)
        } else {
            GRID_HZ
        }
        val axes = listOf(x, y, z).map { boxFilter(boxFilter(it, n, width), n, width) }

        // Lagesprünge: Richtungsänderung über eine Sekunde
        val bad = BooleanArray(n)
        for (k in JUMP_SPAN / 2 until n - JUMP_SPAN / 2) {
            var sq = 0.0
            for (a in axes) {
                val d = a[k + JUMP_SPAN / 2] - a[k - JUMP_SPAN / 2]
                sq += d * d
            }
            if (sq > JUMP_MG * JUMP_MG) {
                for (j in max(0, k - JUMP_GUARD)..min(n - 1, k + JUMP_GUARD)) bad[j] = true
            }
        }

        val num = DoubleArray(MAX_LAG + 2)
        val den = DoubleArray(MAX_LAG + 2)
        var quiet = 0
        var k = 0
        while (k < n) {
            if (bad[k]) {
                k++
                continue
            }
            var e = k
            while (e < n && !bad[e]) e++
            val length = e - k
            if (length >= MIN_SEGMENT) {
                quiet += length
                // Ränder ausblenden, an denen der Trend nur einseitig gemittelt ist
                val trim = if (length > 2 * EDGE_TRIM + MIN_SEGMENT) EDGE_TRIM else 0
                val len = length - 2 * trim
                val seg = axes.map { a ->
                    val part = a.copyOfRange(k, e)
                    val trend = movingAverage(part, length, 2 * TREND_HALF + 1)
                    DoubleArray(len) { i -> part[trim + i] - trend[trim + i] }
                }
                for (lag in 0 until min(MAX_LAG + 2, len - 20)) {
                    var p = 0.0
                    var ea = 0.0
                    var eb = 0.0
                    for (s in seg) {
                        for (i in 0 until len - lag) {
                            p += s[i] * s[i + lag]
                            ea += s[i] * s[i]
                            eb += s[i + lag] * s[i + lag]
                        }
                    }
                    num[lag] += p
                    den[lag] += sqrt(ea * eb)
                }
            }
            k = e
        }
        if (quiet < n * MIN_COVERAGE) return null

        val r = DoubleArray(MAX_LAG + 2) { if (den[it] > 0.0) num[it] / den[it] else Double.NEGATIVE_INFINITY }
        var strongest = Double.NEGATIVE_INFINITY
        for (lag in MIN_LAG until MAX_LAG) strongest = max(strongest, r[lag])
        var best = -1
        var trough = Double.POSITIVE_INFINITY
        for (lag in JUMP_SPAN / 2 until MIN_LAG) trough = min(trough, r[lag])
        for (lag in MIN_LAG until MAX_LAG) {
            val v = r[lag]
            if (v >= r[lag - 1] && v >= r[lag + 1] && v >= MIN_CORRELATION && v >= NEAR_MAX * strongest &&
                v - trough >= MIN_PROMINENCE
            ) {
                best = lag
                break
            }
            trough = min(trough, v)
        }
        if (best < 0) return null

        // Oktavprüfung: Wiederholt sich die Bewegung schon nach der halben Dauer (positive Spitze), war das die
        // doppelte Atemdauer. Bei einem echten langsamen Atemzug mit Oberwelle ist die Korrelation dort negativ.
        if (best / 2 >= MIN_LAG) {
            val lo = max(MIN_LAG, (best * 0.42).toInt())
            val hi = min(best - 1, (best * 0.58).toInt() + 1)
            var half = -1
            for (lag in lo..hi) {
                if (r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1] && (half < 0 || r[lag] > r[half])) half = lag
            }
            if (half > 0 && r[half] >= HALF_MIN_CORRELATION && r[half] >= HALF_RATIO * r[best]) best = half
        }

        val p0 = r[best - 1]
        val p1 = r[best]
        val p2 = r[best + 1]
        val curve = p0 - 2.0 * p1 + p2
        val shift = if (curve != 0.0) (0.5 * (p0 - p2) / curve).coerceIn(-0.5, 0.5) else 0.0
        val period = best + shift
        if (quiet / period < MIN_CYCLES) return null
        return 60.0 * GRID_HZ / period
    }

    /**
     * Zentrierter gleitender Mittelwert über eine gebrochene Breite [width] (in Rasterschritten): jeder Wert zählt mit
     * dem Anteil, mit dem sein Rasterintervall im Fenster liegt. Am Rand wird über das Vorhandene gemittelt.
     */
    private fun boxFilter(v: DoubleArray, n: Int, width: Double): DoubleArray {
        val half = width / 2.0
        val reach = ceil(half + 0.5).toInt()
        val weights = DoubleArray(2 * reach + 1) { idx ->
            val j = idx - reach
            // Überlappung von [j − 0,5; j + 0,5] mit [−half; half]
            max(0.0, min(j + 0.5, half) - max(j - 0.5, -half))
        }
        return DoubleArray(n) { i ->
            var sum = 0.0
            var w = 0.0
            for (idx in weights.indices) {
                val wt = weights[idx]
                if (wt == 0.0) continue
                val j = i + idx - reach
                if (j < 0 || j >= n) continue
                sum += wt * v[j]
                w += wt
            }
            sum / w
        }
    }

    /** Zentrierter gleitender Mittelwert über [width] Werte, am Rand über die vorhandenen. */
    private fun movingAverage(v: DoubleArray, n: Int, width: Int): DoubleArray {
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + v[i]
        val before = width / 2
        val after = width - 1 - before
        return DoubleArray(n) { i ->
            val lo = max(0, i - before)
            val hi = min(n - 1, i + after)
            (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1)
        }
    }
}
