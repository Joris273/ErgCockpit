package de.ergcockpit.core.dsp

import kotlin.math.abs

/** Einordnung eines R-R-Intervalls durch die Artefakt-Erkennung. */
enum class ArtifactType {
    NONE,

    /** außerhalb des physiologisch möglichen Bereichs */
    OUT_OF_RANGE,

    /** deutlich kürzer als erwartet (Zusatzschlag, Extrasystole, Störimpuls) */
    TOO_SHORT,

    /** deutlich länger als erwartet (ausgelassener Schlag, kompensatorische Pause) */
    TOO_LONG,
}

/**
 * Ein R-R-Intervall mit Zeitstempel und Markierung. Der Rohwert [rrMs] wird nie verändert;
 * die Markierung gilt nur für abgeleitete Größen (DFA a1, Atemfrequenz).
 */
data class RrBeat(
    /** Ende des Intervalls als Epochenzeit in ms */
    val timeMs: Long,
    val rrMs: Double,
    val artifact: ArtifactType = ArtifactType.NONE,
) {
    val isArtifact: Boolean get() = artifact != ArtifactType.NONE
}

/**
 * Schwellenwert-Verfahren für R-R-Artefakte, angelehnt an die HF-abhängige Schwelle gängiger
 * DFA-a1-Werkzeuge: bei niedriger HF (starke natürliche Variabilität) 25 %, bei hoher HF 5 %,
 * dazwischen linear.
 *
 * Ein Intervall gilt nur dann als Artefakt, wenn es sowohl vom letzten gültigen Intervall als
 * auch vom Median der letzten gültigen Intervalle um mehr als die Schwelle abweicht. So bleiben
 * schnelle, echte HF-Änderungen (Antritt, Intervallende) unmarkiert, während Einzelausreißer
 * beide Bezüge verletzen.
 */
class RrArtifactDetector(
    private val minRrMs: Double = 270.0,
    private val maxRrMs: Double = 2200.0,
    private val lowHrThreshold: Double = 0.25,
    private val highHrThreshold: Double = 0.05,
    private val lowHrBpm: Double = 80.0,
    private val highHrBpm: Double = 95.0,
    private val referenceBeats: Int = 5,
    private val rebaselineAfter: Int = 5,
) {
    private val accepted = ArrayDeque<Double>()
    private val rejectedRun = ArrayList<Double>()

    fun reset() {
        accepted.clear()
        rejectedRun.clear()
    }

    /** Aktuelle relative Schwelle für die gegebene Bezugs-HF. */
    fun thresholdFor(referenceRrMs: Double): Double {
        val hr = 60_000.0 / referenceRrMs
        return when {
            hr <= lowHrBpm -> lowHrThreshold
            hr >= highHrBpm -> highHrThreshold
            else -> lowHrThreshold + (highHrThreshold - lowHrThreshold) * (hr - lowHrBpm) / (highHrBpm - lowHrBpm)
        }
    }

    /** Ordnet das nächste Intervall der Reihe ein. */
    fun classify(rrMs: Double): ArtifactType {
        if (!rrMs.isFinite() || rrMs < minRrMs || rrMs > maxRrMs) {
            rejectedRun.clear()
            return ArtifactType.OUT_OF_RANGE
        }
        if (accepted.isEmpty()) {
            accept(rrMs)
            return ArtifactType.NONE
        }
        val last = accepted.last()
        val median = median(accepted)
        val threshold = thresholdFor(median)
        val devLast = (rrMs - last) / last
        val devMedian = (rrMs - median) / median
        if (abs(devLast) <= threshold || abs(devMedian) <= threshold) {
            accept(rrMs)
            return ArtifactType.NONE
        }

        // Hält ein neuer, in sich stimmiger Pegel an, ist er echt (z. B. nach Kontaktverlust).
        rejectedRun.add(rrMs)
        if (rejectedRun.size >= rebaselineAfter) {
            val run = rejectedRun.takeLast(rebaselineAfter)
            val lo = run.min()
            val hi = run.max()
            if ((hi - lo) / lo <= REBASELINE_SPREAD) {
                accepted.clear()
                run.forEach { accepted.addLast(it) }
                rejectedRun.clear()
                return ArtifactType.NONE
            }
            if (rejectedRun.size > 4 * rebaselineAfter) rejectedRun.removeAt(0)
        }
        return if (devMedian < 0) ArtifactType.TOO_SHORT else ArtifactType.TOO_LONG
    }

    private fun accept(rrMs: Double) {
        accepted.addLast(rrMs)
        while (accepted.size > referenceBeats) accepted.removeFirst()
        rejectedRun.clear()
    }

    private fun median(values: Collection<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else 0.5 * (sorted[mid - 1] + sorted[mid])
    }

    private companion object {
        const val REBASELINE_SPREAD = 0.15
    }
}
