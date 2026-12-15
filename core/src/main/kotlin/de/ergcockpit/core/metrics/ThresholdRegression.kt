package de.ergcockpit.core.metrics

/** Ein verlässlicher DFA-a1-Wert mit zugehöriger Herzfrequenz und Leistung. */
data class DfaPoint(val hr: Double, val powerW: Double, val alpha1: Double)

/** Gerade alpha1 = intercept + slope · x samt Güte. */
data class RegressionLine(val slope: Double, val intercept: Double, val r2: Double) {
    /** x-Wert, bei dem die Gerade [alpha] erreicht */
    fun xAt(alpha: Double): Double = (alpha - intercept) / slope
}

/**
 * Schätzung der Schwellen aus dem DFA-a1-Verlauf.
 *
 * @param hrAtVt1 Herzfrequenz bei DFA a1 = 0,75 (erste Schwelle)
 * @param hrAtVt2 Herzfrequenz bei DFA a1 = 0,50 (zweite Schwelle, Extrapolation möglich)
 */
data class ThresholdEstimate(
    val points: Int,
    val hrLine: RegressionLine?,
    val powerLine: RegressionLine?,
    val hrAtVt1: Double?,
    val powerAtVt1: Double?,
    val hrAtVt2: Double?,
    val powerAtVt2: Double?,
)

/**
 * Lineare Regression von DFA a1 über Herzfrequenz und Leistung im Übergangsbereich
 * (Standard 1,0 bis 0,5) zur Ablesung der Schwellen bei 0,75 und 0,5.
 */
object ThresholdRegression {

    const val VT1_ALPHA = 0.75
    const val VT2_ALPHA = 0.50
    private const val MIN_POINTS = 8
    private const val MIN_ALPHA_SPAN = 0.15

    fun estimate(points: List<DfaPoint>, lower: Double = 0.5, upper: Double = 1.0): ThresholdEstimate? {
        val band = points.filter {
            it.alpha1.isFinite() && it.alpha1 in lower..upper && it.hr.isFinite() && it.powerW.isFinite()
        }
        if (band.size < MIN_POINTS) return null
        if (band.maxOf { it.alpha1 } - band.minOf { it.alpha1 } < MIN_ALPHA_SPAN) return null

        // Nur eine fallende Gerade ist physiologisch sinnvoll: DFA a1 sinkt mit der Belastung.
        val hrLine = fit(band.map { it.hr }, band.map { it.alpha1 })?.takeIf { it.slope < 0.0 }
        val powerLine = fit(band.map { it.powerW }, band.map { it.alpha1 })?.takeIf { it.slope < 0.0 }
        if (hrLine == null && powerLine == null) return null
        return ThresholdEstimate(
            points = band.size,
            hrLine = hrLine,
            powerLine = powerLine,
            hrAtVt1 = hrLine?.xAt(VT1_ALPHA),
            powerAtVt1 = powerLine?.xAt(VT1_ALPHA),
            hrAtVt2 = hrLine?.xAt(VT2_ALPHA),
            powerAtVt2 = powerLine?.xAt(VT2_ALPHA),
        )
    }

    /** Ausgleichsgerade y über x; `null`, wenn x keine Streuung hat. */
    fun fit(x: List<Double>, y: List<Double>): RegressionLine? {
        val n = minOf(x.size, y.size)
        if (n < 2) return null
        val mx = x.take(n).average()
        val my = y.take(n).average()
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        for (i in 0 until n) {
            sxx += (x[i] - mx) * (x[i] - mx)
            sxy += (x[i] - mx) * (y[i] - my)
            syy += (y[i] - my) * (y[i] - my)
        }
        if (sxx <= 0.0) return null
        val slope = sxy / sxx
        val r2 = if (syy > 0.0) (sxy * sxy) / (sxx * syy) else 0.0
        return RegressionLine(slope, my - slope * mx, r2)
    }
}
