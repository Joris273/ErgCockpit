package de.ergcockpit.core.domain

import de.ergcockpit.core.metrics.PowerMetrics
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Leistungsvorgabe eines Schritts: absolut in Watt oder relativ zur FTP. */
@Serializable
sealed interface PowerSpec {
    fun watts(ftpW: Int): Double

    @Serializable
    @SerialName("w")
    data class Watts(val w: Double) : PowerSpec {
        override fun watts(ftpW: Int): Double = w
    }

    @Serializable
    @SerialName("pct")
    data class PercentFtp(val pct: Double) : PowerSpec {
        override fun watts(ftpW: Int): Double = pct / 100.0 * ftpW
    }
}

@Serializable
enum class StepKind { WARMUP, STEADY, WORK, RECOVERY, RAMP, COOLDOWN, FREE }

@Serializable
enum class WorkoutSource { INTERVALS_ICU, FILE_ZWO, FILE_ERG, FILE_MRC, FREE_ERG, FTP_RPO, FTP_RAMP }

/**
 * Ein Abschnitt des Workouts.
 *
 * @param start Leistung am Anfang; `null` = kein ERG-Ziel (freie Fahrt)
 * @param end Leistung am Ende; weicht sie von [start] ab, ist der Schritt eine Rampe
 * @param hrPlus Vorgabe für HR+ in diesem Schritt; `null` = globale Einstellung gilt
 * @param openEnded Schritt läuft, bis der Nutzer weiterschaltet
 * @param free freie Fahrt gegen eine Steigung (nur sinnvoll ohne [start])
 * @param testPhase Phase des FTP-Tests, zu der der Schritt gehört
 */
@Serializable
data class WorkoutStep(
    val name: String,
    val durationS: Int,
    val start: PowerSpec?,
    val end: PowerSpec? = start,
    val kind: StepKind = StepKind.STEADY,
    val hrLowBpm: Int? = null,
    val hrHighBpm: Int? = null,
    val cadenceLow: Int? = null,
    val cadenceHigh: Int? = null,
    val hrPlus: Boolean? = null,
    val openEnded: Boolean = false,
    val text: String? = null,
    /** Überschrift des Blocks, zu dem der Schritt gehört (z. B. "Main Set") */
    val section: String? = null,
    val free: FreeLoad? = null,
    val testPhase: TestPhase? = null,
) {
    val isRamp: Boolean get() = start != null && end != null && start != end

    /** Sollleistung nach [elapsedS] Sekunden im Schritt; `null` ohne ERG-Ziel. */
    fun targetW(elapsedS: Double, ftpW: Int, durationOverrideS: Int = durationS): Double? {
        val from = start?.watts(ftpW) ?: return null
        val to = (end ?: start).watts(ftpW)
        if (from == to || durationOverrideS <= 0) return from
        val fraction = (elapsedS / durationOverrideS).coerceIn(0.0, 1.0)
        return from + (to - from) * fraction
    }

    /** mittlere Sollleistung des Schritts */
    fun meanTargetW(ftpW: Int): Double? {
        val from = start?.watts(ftpW) ?: return null
        return 0.5 * (from + (end ?: start).watts(ftpW))
    }

    /** Der Schritt beginnt nach [previous] eine neue Phase eines FTP-Tests. */
    fun beginsTestPhase(previous: WorkoutStep?): Boolean = testPhase != null && testPhase != previous?.testPhase
}

@Serializable
data class Workout(
    val id: String,
    val name: String,
    val description: String = "",
    val steps: List<WorkoutStep>,
    val source: WorkoutSource,
    /** geplantes Datum (ISO, lokal) bei Kalender-Workouts */
    val plannedDate: String? = null,
) {
    /** Gesamtdauer in Sekunden; `null`, wenn ein Schritt offen endet */
    val totalDurationS: Int?
        get() = if (steps.any { it.openEnded }) null else steps.sumOf { it.durationS }

    /** FTP-Test, den dieses Workout fährt, sonst `null` */
    val ftpTest: FtpTestKind?
        get() = when (source) {
            WorkoutSource.FTP_RPO -> FtpTestKind.RPO
            WorkoutSource.FTP_RAMP -> FtpTestKind.RAMP
            else -> null
        }

    /** Planwerte für die Vorschau. */
    fun stats(ftpW: Int): WorkoutStats {
        val metrics = PowerMetrics(ftpW)
        var seconds = 0
        for (step in steps) {
            if (step.openEnded) continue
            for (s in 0 until step.durationS) {
                metrics.add(step.targetW(s + 0.5, ftpW) ?: step.free?.expectedW?.toDouble() ?: 0.0)
                seconds++
            }
        }
        return WorkoutStats(
            durationS = seconds,
            avgPowerW = metrics.avgPowerW,
            normalizedPowerW = metrics.normalizedPowerW,
            intensityFactor = metrics.intensityFactor,
            tss = metrics.tss,
            workKj = metrics.workKj,
        )
    }
}

data class WorkoutStats(
    val durationS: Int,
    val avgPowerW: Double?,
    val normalizedPowerW: Double?,
    val intensityFactor: Double?,
    val tss: Double?,
    val workKj: Double,
)
