package de.ergcockpit.core.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Schätzt die Atemfrequenz aus der respiratorischen Sinusarrhythmie: Die R-R-Reihe wird auf ein
 * gleichmäßiges Raster gebracht, vom langsamen Trend befreit und im Atemband auf eine klare
 * Spektralspitze untersucht. Ohne deutliche Spitze gibt es keinen Wert – lieber keine Zahl als
 * eine erfundene.
 */
object RespirationEstimator {

    private const val SAMPLE_RATE_HZ = 4.0
    private const val MIN_FREQ_HZ = 0.12
    private const val MAX_FREQ_HZ = 0.85
    private const val FREQ_STEP_HZ = 0.005
    private const val PEAK_HALF_WIDTH_HZ = 0.03
    private const val MIN_CONCENTRATION = 0.40
    private const val MIN_SPAN_S = 30.0

    /**
     * @param timesS Zeitpunkte der Schläge in Sekunden (aufsteigend)
     * @param rrMs zugehörige bereinigte R-R-Intervalle in ms
     * @return Atemzüge je Minute oder `null`, wenn keine klare Atemmodulation erkennbar ist
     */
    fun estimate(timesS: DoubleArray, rrMs: DoubleArray): Double? {
        val n = min(timesS.size, rrMs.size)
        if (n < 30) return null
        val span = timesS[n - 1] - timesS[0]
        if (span < MIN_SPAN_S) return null

        // 1. Lineare Interpolation auf 4 Hz
        val samples = (span * SAMPLE_RATE_HZ).toInt() + 1
        val x = DoubleArray(samples)
        var j = 0
        for (k in 0 until samples) {
            val t = timesS[0] + k / SAMPLE_RATE_HZ
            while (j < n - 2 && timesS[j + 1] < t) j++
            val t0 = timesS[j]
            val t1 = timesS[j + 1]
            val w = if (t1 > t0) ((t - t0) / (t1 - t0)).coerceIn(0.0, 1.0) else 0.0
            x[k] = rrMs[j] + w * (rrMs[j + 1] - rrMs[j])
        }

        // 2. Langsamen Trend entfernen (gleitender Mittelwert über 8 s) und Hann-Fenster anlegen
        val half = (4.0 * SAMPLE_RATE_HZ).toInt()
        val prefix = DoubleArray(samples + 1)
        for (k in 0 until samples) prefix[k + 1] = prefix[k] + x[k]
        val detrended = DoubleArray(samples)
        for (k in 0 until samples) {
            val lo = maxOf(0, k - half)
            val hi = minOf(samples - 1, k + half)
            val mean = (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1)
            val window = 0.5 * (1.0 - cos(2.0 * PI * k / (samples - 1)))
            detrended[k] = (x[k] - mean) * window
        }

        // 3. Spektrum im Atemband; oberhalb der halben Herzfrequenz ist die Reihe nicht auflösbar
        val meanHrHz = (n - 1) / span
        val fMax = min(MAX_FREQ_HZ, 0.5 * meanHrHz * 0.95)
        if (fMax <= MIN_FREQ_HZ + 4 * FREQ_STEP_HZ) return null
        val bins = ((fMax - MIN_FREQ_HZ) / FREQ_STEP_HZ).toInt() + 1
        val power = DoubleArray(bins)
        var total = 0.0
        var peak = 0
        for (b in 0 until bins) {
            val f = MIN_FREQ_HZ + b * FREQ_STEP_HZ
            val omega = 2.0 * PI * f / SAMPLE_RATE_HZ
            var re = 0.0
            var im = 0.0
            for (k in 0 until samples) {
                re += detrended[k] * cos(omega * k)
                im -= detrended[k] * sin(omega * k)
            }
            // Gewichtung mit f²: entspricht dem Spektrum der Differenzenreihe. Die langsame
            // Variabilität der Herzfrequenz (Leistung ∝ 1/f bis 1/f²) dominiert sonst den unteren
            // Bandrand und würde als Atemfrequenz von 8–10/min fehlgedeutet.
            power[b] = (re * re + im * im) * f * f
            total += power[b]
            if (power[b] > power[peak]) peak = b
        }
        if (!(total > 0.0)) return null
        // Eine Spitze am Bandrand ist kein Maximum, sondern eine Flanke.
        if (peak == 0 || peak == bins - 1) return null

        // 4. Qualität: Anteil der Bandleistung in der Umgebung der Spitze
        val halfBins = (PEAK_HALF_WIDTH_HZ / FREQ_STEP_HZ).toInt()
        var near = 0.0
        for (b in maxOf(0, peak - halfBins)..minOf(bins - 1, peak + halfBins)) near += power[b]
        if (near / total < MIN_CONCENTRATION) return null

        // 5. Parabel durch die drei Punkte um die Spitze für eine feinere Frequenz
        val p0 = power[peak - 1]
        val p1 = power[peak]
        val p2 = power[peak + 1]
        val denom = p0 - 2.0 * p1 + p2
        val shift = if (denom != 0.0) (0.5 * (p0 - p2) / denom).coerceIn(-0.5, 0.5) else 0.0
        return (MIN_FREQ_HZ + (peak + shift) * FREQ_STEP_HZ) * 60.0
    }
}
