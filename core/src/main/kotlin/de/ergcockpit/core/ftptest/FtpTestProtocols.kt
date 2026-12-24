package de.ergcockpit.core.ftptest

import de.ergcockpit.core.domain.FreeLoad
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.physics.PhysicsParams
import de.ergcockpit.core.physics.SpeedModel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Einstellungen des RPO-Tests 1–12.
 *
 * @param warmupPct Leistung der ersten fünf Minuten in % der FTP
 * @param gradeShiftPct verschiebt die Startsteigung beider Testblöcke (für schwerere oder leichtere Gänge)
 */
data class RpoConfig(val warmupPct: Int = 55, val gradeShiftPct: Double = 0.0)

/**
 * Einstellungen des FTP-Stufentests.
 *
 * @param startW Leistung der ersten Stufe
 * @param stepW Steigerung je Stufe
 * @param stepSeconds Dauer einer Stufe
 */
data class RampConfig(val startW: Int = 100, val stepW: Int = 20, val stepSeconds: Int = 60)

/**
 * Baut die beiden FTP-Tests als normale Workouts: Sie laufen durch denselben Player, werden aufgezeichnet und
 * exportiert wie jede Einheit, und jeder Schritt beginnt eine Runde. Alle Sollwerte stehen fest in Watt, damit sie
 * sich nicht verschieben, wenn die FTP noch während des Ausfahrens übernommen wird. HR+ und DFA-Wächter ruhen.
 */
object FtpTestProtocols {

    const val SPRINT_S = 60
    const val TRIAL_S = 720
    const val RECOVERY_S = 1200

    const val SPRINT_TEXT = "60 Sekunden ALL-OUT – kein Pacing, alles geben!"
    const val RECOVERY_TEXT = "Aktive Erholung für vollständigen Laktatabbau – sehr locker treten."
    const val TRIAL_TEXT = "12 Minuten gleichmäßig am Limit – kontrolliert anfahren, nicht überpacen!"
    const val SPIN_UP_TEXT = "Hohe Trittfrequenz 105–115 rpm!"
    const val PREPARE_TEXT = "Gleich 1 min All-out ohne ERG – jetzt einen mittleren Gang einlegen."
    const val RAMP_TEXT = "Trittfrequenz halten, bis nichts mehr geht – dann Test beenden."

    /** Einstellbereiche für die Auswahl */
    val WARMUP_PCT = 40..70
    val RAMP_START_W = 80..200
    val RAMP_STEPS_W = listOf(15, 20, 25)
    const val GRADE_SHIFT_MAX = 3.0

    /** Ohne hinterlegte FTP wird mit diesem Wert gerechnet; das Einfahren des Stufentests liegt dann bei 100 W. */
    private const val ASSUMED_FTP_W = 200

    private const val EASY_MAX_W = 100.0
    private const val EASY_FTP_FRACTION = 0.45

    /** erwartete Leistung der Testblöcke als Vielfaches der FTP, nur für Startsteigung und Vorschau */
    private const val SPRINT_EXPECTED = 2.0
    private const val TRIAL_EXPECTED = 1.10

    /** Die Rampe endet von Hand; so weit reicht sie, damit auch eine viel zu niedrig hinterlegte FTP nicht begrenzt. */
    private const val RAMP_REACH_FTP = 2.5
    private const val RAMP_REACH_W = 600.0
    private const val RAMP_LIMIT_W = 1500.0

    /** Geschwindigkeit, für die die Startsteigung gerechnet ist: mittlerer Gang bei rund 90 Umdrehungen */
    private const val START_SPEED_MS = 10.0
    private const val START_GRADE_MAX = 8.0

    /** Erholung und Ausfahren: 100 W, höchstens 45 % der FTP */
    fun easyW(ftpW: Int): Int = min(EASY_MAX_W, EASY_FTP_FRACTION * known(ftpW)).toInt()

    fun rpo(ftpW: Int, physics: PhysicsParams = PhysicsParams(), config: RpoConfig = RpoConfig()): Workout {
        val ftp = known(ftpW)
        fun warmup(name: String, seconds: Int, pct: Double) = step(name, seconds, pct / 100.0 * ftp, StepKind.WARMUP, TestPhase.WARMUP)
        fun allOut(name: String, seconds: Int, factor: Double, phase: TestPhase, text: String): WorkoutStep {
            val expected = (factor * ftp).roundToInt()
            val grade = startGrade(expected.toDouble(), physics) + config.gradeShiftPct
            return WorkoutStep(
                name, seconds, start = null, kind = StepKind.WORK, hrPlus = false, text = text,
                free = FreeLoad(grade, expected), testPhase = phase,
            )
        }
        val easy = easyW(ftpW).toDouble()
        val steps = buildList {
            add(warmup("Einfahren", 300, config.warmupPct.toDouble()).copy(text = "Locker einfahren – danach 3 Spin-ups mit hoher Trittfrequenz."))
            for (n in 1..3) {
                add(warmup("Spin-up $n", 15, 97.5).copy(cadenceLow = 105, cadenceHigh = 115, text = SPIN_UP_TEXT))
                add(warmup("Locker $n", 45, 50.0).copy(text = "Locker kurbeln."))
            }
            add(warmup("Locker rollen", 120, 50.0).copy(text = PREPARE_TEXT))
            add(allOut("1 min All-out", SPRINT_S, SPRINT_EXPECTED, TestPhase.SPRINT, SPRINT_TEXT))
            add(step("Aktive Erholung", RECOVERY_S, easy, StepKind.RECOVERY, TestPhase.RECOVERY, RECOVERY_TEXT))
            add(allOut("12 min Zeitfahren", TRIAL_S, TRIAL_EXPECTED, TestPhase.TRIAL, TRIAL_TEXT))
            add(step("Ausfahren", 300, easy, StepKind.COOLDOWN, TestPhase.COOLDOWN))
        }
        return Workout(
            id = "ftp-rpo-$ftpW-${config.warmupPct}-${config.gradeShiftPct}",
            name = "RPO 1–12 FTP-Test",
            description = "1 min All-out, 20 min locker, 12 min All-out. FTP = P12 minus 5 % von P1.",
            steps = steps,
            source = WorkoutSource.FTP_RPO,
        )
    }

    fun ramp(ftpW: Int, config: RampConfig = RampConfig()): Workout {
        require(config.stepW > 0 && config.stepSeconds > 0) { "Stufen brauchen Höhe und Dauer" }
        val ftp = known(ftpW)
        val reach = max(RAMP_REACH_W, RAMP_REACH_FTP * ftp).coerceAtMost(RAMP_LIMIT_W).toInt()
        val watts = (config.startW..max(config.startW, reach) step config.stepW).toList()
        val steps = buildList {
            add(step("Einfahren", 300, 0.5 * ftp, StepKind.WARMUP, TestPhase.WARMUP, "Locker einfahren – danach steigt die Leistung jede Minute."))
            watts.forEachIndexed { i, w ->
                add(
                    step("Stufe ${i + 1} · $w W", config.stepSeconds, w.toDouble(), StepKind.WORK, TestPhase.RAMP, RAMP_TEXT)
                        // Die letzte Stufe bleibt stehen: Aus der Rampe geht es nur über „Test beenden“ ins Ausfahren
                        .copy(openEnded = i == watts.lastIndex),
                )
            }
            add(step("Ausfahren", 300, easyW(ftpW).toDouble(), StepKind.COOLDOWN, TestPhase.COOLDOWN))
        }
        return Workout(
            id = "ftp-ramp-$ftpW-${config.startW}-${config.stepW}-${config.stepSeconds}",
            name = "FTP-Stufentest",
            description = "Ab ${config.startW} W jede Minute +${config.stepW} W bis zur Ausbelastung. FTP = 75 % der besten Minute.",
            steps = steps,
            source = WorkoutSource.FTP_RAMP,
        )
    }

    /** Steigung, bei der [watts] an der Kurbel [START_SPEED_MS] ergeben, auf halbe Prozent gerundet. */
    fun startGrade(watts: Double, physics: PhysicsParams): Double {
        val drag = 0.5 * physics.rho * physics.cdA * START_SPEED_MS * START_SPEED_MS
        val climb = watts * (1.0 - physics.drivetrainLoss) / START_SPEED_MS - drag
        val gradePct = 100.0 * (climb / (physics.massKg * SpeedModel.G) - physics.crr)
        return ((gradePct * 2).roundToInt() / 2.0).coerceIn(0.0, START_GRADE_MAX)
    }

    private fun known(ftpW: Int): Int = if (ftpW > 0) ftpW else ASSUMED_FTP_W

    private fun step(name: String, seconds: Int, watts: Double, kind: StepKind, phase: TestPhase, text: String? = null) = WorkoutStep(
        name, seconds, start = PowerSpec.Watts(watts.roundToInt().toDouble()), kind = kind, hrPlus = false, text = text, testPhase = phase,
    )
}
