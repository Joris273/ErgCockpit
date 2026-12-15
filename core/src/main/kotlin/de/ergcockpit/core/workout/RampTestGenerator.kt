package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import kotlin.math.roundToInt

/**
 * Einstellungen des DFA-a1-Stufentests.
 *
 * @param startPct Leistung der ersten Stufe in % der FTP
 * @param stepWatts Steigerung je Stufe
 * @param maxPct die Stufen enden spätestens bei dieser Leistung in % der FTP
 */
data class RampTestConfig(
    val warmupMinutes: Int = 10,
    val warmupPct: Double = 45.0,
    val startPct: Double = 52.5,
    val stepMinutes: Int = 6,
    val stepWatts: Int = 20,
    val maxPct: Double = 130.0,
    val cooldownMinutes: Int = 10,
    val cooldownPct: Double = 40.0,
)

/**
 * Erzeugt den Stufentest zur Bestimmung der ersten Schwelle: lockeres Einfahren, danach
 * gleich lange Stufen mit fester Watt-Steigerung. Abgebrochen wird von Hand, sobald DFA a1
 * stabil unter 0,5 liegt – dafür springt man zum letzten Schritt (Ausfahren).
 */
object RampTestGenerator {

    fun generate(ftpW: Int, config: RampTestConfig = RampTestConfig()): Workout {
        val steps = ArrayList<WorkoutStep>()
        steps += WorkoutStep(
            name = "Einfahren",
            durationS = config.warmupMinutes * 60,
            start = PowerSpec.PercentFtp(config.warmupPct),
            kind = StepKind.WARMUP,
            hrPlus = false,
        )
        // Erste Stufe auf 5 W gerundet, damit die Stufen glatte Wattwerte haben.
        val first = ((config.startPct / 100.0 * ftpW) / 5.0).roundToInt() * 5
        val maxWatts = config.maxPct / 100.0 * ftpW
        var watts = first
        var number = 1
        while (watts <= maxWatts && number <= MAX_STAGES) {
            steps += WorkoutStep(
                name = "Stufe $number · $watts W",
                durationS = config.stepMinutes * 60,
                start = PowerSpec.Watts(watts.toDouble()),
                kind = StepKind.WORK,
                hrPlus = false,
            )
            watts += config.stepWatts
            number++
        }
        steps += WorkoutStep(
            name = "Ausfahren",
            durationS = config.cooldownMinutes * 60,
            start = PowerSpec.PercentFtp(config.cooldownPct),
            kind = StepKind.COOLDOWN,
            hrPlus = false,
        )
        return Workout(
            id = "ramp-${config.stepMinutes}min-${config.stepWatts}w-$ftpW",
            name = "DFA-a1-Stufentest (${config.stepMinutes} min, +${config.stepWatts} W)",
            description = "Abbruch von Hand, sobald DFA a1 stabil unter 0,50 liegt; danach zum Ausfahren springen.",
            steps = steps,
            source = WorkoutSource.RAMP_TEST,
        )
    }

    /** Freier ERG-Modus: ein offener Schritt mit von Hand gesetzter Leistung. */
    fun freeErg(startWatts: Int): Workout = Workout(
        id = "free-erg",
        name = "Freies ERG",
        steps = listOf(
            WorkoutStep(
                name = "Freies ERG",
                durationS = 0,
                start = PowerSpec.Watts(startWatts.toDouble()),
                kind = StepKind.FREE,
                openEnded = true,
            ),
        ),
        source = WorkoutSource.FREE_ERG,
    )

    private const val MAX_STAGES = 30
}
