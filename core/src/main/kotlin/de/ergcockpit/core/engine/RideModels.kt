package de.ergcockpit.core.engine

import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.metrics.PowerMetrics

/**
 * Ein aufgezeichneter Sekundenwert. Pausen erzeugen keine Samples; [timeMs] springt dann.
 *
 * @param timeMs Epochenzeit in ms
 * @param elapsedS laufende Nummer der Fahrsekunde (ab 1)
 * @param targetW an den Trainer gesendete Sollleistung
 * @param baseTargetW Sollleistung laut Workout inkl. manuellem Bias, vor HR+
 * @param reductionW Drosselung durch HR+ und DFA-Wächter
 * @param alpha1 finaler robuster DFA-α1-Wert (siehe [Alpha1Final]); leer, solange das Fenster noch nicht final
 *   ist, und bei Qualität „ungültig“
 * @param alpha1Quality Qualität des zugehörigen Fensters
 */
data class RideSample(
    val timeMs: Long,
    val elapsedS: Int,
    val powerW: Int?,
    val heartRate: Int?,
    val cadence: Int?,
    val speedMs: Double,
    val distanceM: Double,
    val targetW: Int? = null,
    val baseTargetW: Int? = null,
    val reductionW: Int = 0,
    val alpha1: Double? = null,
    val alpha1Quality: Alpha1Quality? = null,
    val respiration: Double? = null,
    val stepIndex: Int = 0,
    val lapIndex: Int = 0,
)

/** Beginn einer Runde: Index des ersten Samples, das zu ihr gehört. */
data class LapMark(
    val index: Int,
    val startSampleIndex: Int,
    val name: String,
    val manual: Boolean,
    val stepIndex: Int? = null,
)

/** Kennzahlen eines Abschnitts (Runde oder ganze Einheit). */
data class RangeStats(
    val startMs: Long,
    val endMs: Long,
    /** Fahrzeit in Sekunden (Anzahl Samples) */
    val timerS: Int,
    val distanceM: Double,
    val avgPowerW: Double?,
    val maxPowerW: Int?,
    val normalizedPowerW: Double?,
    val avgHeartRate: Double?,
    val maxHeartRate: Int?,
    val avgCadence: Double?,
    val maxCadence: Int?,
    val avgSpeedMs: Double,
    val maxSpeedMs: Double,
    val avgAlpha1: Double?,
    val avgRespiration: Double?,
    val workKj: Double,
    val throttledSeconds: Int,
    /** TSS aus [PowerMetrics] (Sekunden mit Leistungswert); `null` ohne FTP oder NP */
    val tss: Double? = null,
) {
    val elapsedS: Double get() = (endMs - startMs) / 1000.0
}

/** Berechnet Abschnitts-Kennzahlen aus den Sekundenwerten – eine Quelle für FIT-Datei und Analyse. */
object RideSummary {

    /**
     * @param from erster Index (einschließlich)
     * @param to letzter Index (ausschließlich)
     * @return `null` für einen leeren Bereich
     */
    fun of(samples: List<RideSample>, from: Int = 0, to: Int = samples.size, ftpW: Int = 0): RangeStats? {
        if (from >= to || from < 0 || to > samples.size) return null
        val range = samples.subList(from, to)
        val metrics = PowerMetrics(ftpW)
        range.forEach { metrics.add(it.powerW?.toDouble()) }
        val hr = range.mapNotNull { it.heartRate }
        // Trittfrequenz 0 (Rollen) zählt nicht in den Durchschnitt, wie bei Radcomputern üblich.
        val cadence = range.mapNotNull { it.cadence }.filter { it > 0 }
        val alpha = range.mapNotNull { it.alpha1 }
        val respiration = range.mapNotNull { it.respiration }
        val startDistance = if (from > 0) samples[from - 1].distanceM else 0.0
        val distance = (range.last().distanceM - startDistance).coerceAtLeast(0.0)
        val first = range.first()
        return RangeStats(
            // Das erste Sample steht am Ende seiner Sekunde; der Abschnitt beginnt eine Sekunde davor.
            startMs = first.timeMs - 1000,
            endMs = range.last().timeMs,
            timerS = range.size,
            distanceM = distance,
            avgPowerW = if (range.any { it.powerW != null }) metrics.avgPowerW else null,
            maxPowerW = range.mapNotNull { it.powerW }.maxOrNull(),
            normalizedPowerW = metrics.normalizedPowerW,
            avgHeartRate = hr.takeIf { it.isNotEmpty() }?.average(),
            maxHeartRate = hr.maxOrNull(),
            avgCadence = cadence.takeIf { it.isNotEmpty() }?.average(),
            maxCadence = cadence.maxOrNull(),
            avgSpeedMs = distance / range.size,
            maxSpeedMs = range.maxOf { it.speedMs },
            avgAlpha1 = alpha.takeIf { it.isNotEmpty() }?.average(),
            avgRespiration = respiration.takeIf { it.isNotEmpty() }?.average(),
            workKj = metrics.workKj,
            throttledSeconds = range.count { it.reductionW > 0 },
            tss = metrics.tss,
        )
    }

    /** Kennzahlen je Runde in der Reihenfolge der Marken. */
    fun laps(samples: List<RideSample>, marks: List<LapMark>, ftpW: Int = 0): List<Pair<LapMark, RangeStats>> {
        val sorted = marks.sortedBy { it.startSampleIndex }
        val out = ArrayList<Pair<LapMark, RangeStats>>()
        for ((i, mark) in sorted.withIndex()) {
            val end = sorted.getOrNull(i + 1)?.startSampleIndex ?: samples.size
            of(samples, mark.startSampleIndex, end, ftpW)?.let { out += mark to it }
        }
        return out
    }
}
