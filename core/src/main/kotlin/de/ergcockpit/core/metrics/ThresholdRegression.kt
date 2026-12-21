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

/** Warum sich aus den Punkten keine Schwelle ablesen lässt. */
enum class ThresholdIssue {
    /** zu wenige Punkte im Übergangsbereich */
    TOO_FEW_POINTS,

    /** α1 hat sich kaum verändert (gleichmäßige Fahrt) */
    SPAN_TOO_SMALL,

    /** α1 fällt nicht erkennbar mit der Belastung */
    NO_CLEAR_RELATION,
}

/** Ergebnis der Auswertung: entweder [estimate] oder der Grund, warum es keine gibt. */
data class ThresholdOutcome(val estimate: ThresholdEstimate?, val issue: ThresholdIssue?, val points: Int)

/**
 * Lineare Regression von DFA a1 über Herzfrequenz und Leistung im Übergangsbereich
 * (Standard 1,0 bis 0,5) zur Ablesung der Schwellen bei 0,75 und 0,5.
 */
object ThresholdRegression {

    const val VT1_ALPHA = 0.75
    const val VT2_ALPHA = 0.50
    const val MIN_POINTS = 8
    private const val MIN_ALPHA_SPAN = 0.15

    /**
     * Mindestgüte jeder Geraden (Startwert vom 21.12.2026, eigene Festlegung ohne Literaturbeleg). Ohne sie ergab
     * eine lockere Fahrt mit R² ≈ 0 eine zweite Schwelle weit über der maximalen Herzfrequenz.
     */
    const val MIN_R2 = 0.5

    fun estimate(points: List<DfaPoint>, lower: Double = 0.5, upper: Double = 1.0): ThresholdEstimate? =
        evaluate(points, lower, upper).estimate

    /** Wie [estimate], nennt aber den Grund, wenn nichts abzulesen ist. */
    fun evaluate(points: List<DfaPoint>, lower: Double = 0.5, upper: Double = 1.0): ThresholdOutcome {
        val band = points.filter {
            it.alpha1.isFinite() && it.alpha1 in lower..upper && it.hr.isFinite() && it.powerW.isFinite()
        }
        fun none(issue: ThresholdIssue) = ThresholdOutcome(null, issue, band.size)
        if (band.size < MIN_POINTS) return none(ThresholdIssue.TOO_FEW_POINTS)
        if (band.maxOf { it.alpha1 } - band.minOf { it.alpha1 } < MIN_ALPHA_SPAN) return none(ThresholdIssue.SPAN_TOO_SMALL)

        // Nur eine deutlich fallende Gerade ist sinnvoll: DFA a1 sinkt mit der Belastung.
        fun usable(line: RegressionLine?) = line?.takeIf { it.slope < 0.0 && it.r2 >= MIN_R2 }
        val hrLine = usable(fit(band.map { it.hr }, band.map { it.alpha1 }))
        val powerLine = usable(fit(band.map { it.powerW }, band.map { it.alpha1 }))
        if (hrLine == null && powerLine == null) return none(ThresholdIssue.NO_CLEAR_RELATION)
        val estimate = ThresholdEstimate(
            points = band.size,
            hrLine = hrLine,
            powerLine = powerLine,
            hrAtVt1 = hrLine?.xAt(VT1_ALPHA),
            powerAtVt1 = powerLine?.xAt(VT1_ALPHA),
            hrAtVt2 = hrLine?.xAt(VT2_ALPHA),
            powerAtVt2 = powerLine?.xAt(VT2_ALPHA),
        )
        return ThresholdOutcome(estimate, null, band.size)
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
