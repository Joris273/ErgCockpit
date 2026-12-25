package de.ergcockpit.core.ftptest

import de.ergcockpit.core.domain.FreeLoad
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.physics.PhysicsParams
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Einstellungen des RPO-Tests 1–12.
 *
 * @param warmupPct Leistung der ersten fünf Minuten in % der FTP
 * @param cadenceShift verschiebt die Zieltrittfrequenz beider All-outs in rpm; niedriger heißt: die Steigung wird größer
 */
data class RpoConfig(val warmupPct: Int = 55, val cadenceShift: Int = 0)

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

    /** Einfahren und Erholung, jeweils samt Vorlauf */
    const val WARMUP_S = 600
    const val RECOVERY_S = 1200

    /** Vorlauf ohne ERG vor jedem All-out, in dem [GearFit] die Steigung auf den Gang einstellt */
    const val LEAD_IN_S = 30

    /** Trittfrequenz, bei der die erwartete Leistung anliegt; so rechnet der Vorlauf die Startsteigung */
    const val SPRINT_RPM = 100
    const val TRIAL_RPM = 95

    const val SPRINT_TEXT = "60 Sekunden ALL-OUT – kein Pacing, alles geben!"
    const val RECOVERY_TEXT = "Aktive Erholung für vollständigen Laktatabbau – sehr locker treten."
    const val TRIAL_TEXT = "12 Minuten gleichmäßig am Limit – kontrolliert anfahren, nicht überpacen!"
    const val SPIN_UP_TEXT = "Hohe Trittfrequenz 105–115 rpm!"
    const val PREPARE_TEXT = "Gleich 1 min All-out ohne ERG – jetzt einen mittleren Gang einlegen."
    const val LEAD_IN_TEXT = "Vorlauf ohne ERG: gleichmäßig weiterrollen, die App misst den Gang."
    const val RAMP_TEXT = "Trittfrequenz halten, bis nichts mehr geht – dann Test beenden."

    /** Einstellbereiche für die Auswahl */
    val WARMUP_PCT = 40..70
    val RAMP_START_W = 80..200
    val RAMP_STEPS_W = listOf(15, 20, 25)
    const val CADENCE_SHIFT_MAX = 15

    /** Ohne hinterlegte FTP wird mit diesem Wert gerechnet; das Einfahren des Stufentests liegt dann bei 100 W. */
    private const val ASSUMED_FTP_W = 200

    private const val EASY_MAX_W = 100.0
    private const val EASY_FTP_FRACTION = 0.45

    /** erwartete Leistung der freien Abschnitte als Vielfaches der FTP, nur für Startsteigung und Vorschau */
    private const val SPRINT_EXPECTED = 2.0
    private const val TRIAL_EXPECTED = 1.10
    private const val LEAD_IN_EXPECTED = 0.5

    /** Die Rampe endet von Hand; so weit reicht sie, damit auch eine viel zu niedrig hinterlegte FTP nicht begrenzt. */
    private const val RAMP_REACH_FTP = 2.5
    private const val RAMP_REACH_W = 600.0
    private const val RAMP_LIMIT_W = 1500.0

    /** Geschwindigkeit, für die die Startsteigung ohne erkannten Gang gerechnet ist: mittlerer Gang bei Zieltrittfrequenz */
    private const val START_SPEED_MS = 10.0
    private const val START_GRADE_MAX = 8.0

    /** Erholung und Ausfahren: 100 W, höchstens 45 % der FTP */
    fun easyW(ftpW: Int): Int = min(EASY_MAX_W, EASY_FTP_FRACTION * known(ftpW)).toInt()

    fun rpo(ftpW: Int, physics: PhysicsParams = PhysicsParams(), config: RpoConfig = RpoConfig()): Workout {
        val ftp = known(ftpW)
        fun warmup(name: String, seconds: Int, pct: Double) = step(name, seconds, pct / 100.0 * ftp, StepKind.WARMUP, TestPhase.WARMUP)
        fun free(name: String, seconds: Int, kind: StepKind, load: FreeLoad, phase: TestPhase, text: String) =
            WorkoutStep(name, seconds, start = null, kind = kind, hrPlus = false, text = text, free = load, testPhase = phase)

        fun allOut(name: String, seconds: Int, factor: Double, rpm: Int, phase: TestPhase, text: String): List<WorkoutStep> {
            val expected = (factor * ftp).roundToInt()
            val load = FreeLoad(startGrade(expected.toDouble(), physics), expected, rpm + config.cadenceShift)
            return listOf(
                // In der Ebene, damit das Umschalten aus dem ERG-Modus sanft ist und sich der Gang messen lässt
                free("Vorlauf", LEAD_IN_S, StepKind.FREE, FreeLoad(0.0, (LEAD_IN_EXPECTED * ftp).roundToInt()), TestPhase.LEAD_IN, LEAD_IN_TEXT),
                free(name, seconds, StepKind.WORK, load, phase, text),
            )
        }
        val easy = easyW(ftpW).toDouble()
        val steps = buildList {
            add(warmup("Einfahren", 300, config.warmupPct.toDouble()).copy(text = "Locker einfahren – danach 3 Spin-ups mit hoher Trittfrequenz."))
            for (n in 1..3) {
                add(warmup("Spin-up $n", 15, 97.5).copy(cadenceLow = 105, cadenceHigh = 115, text = SPIN_UP_TEXT))
                add(warmup("Locker $n", 45, 50.0).copy(text = "Locker kurbeln."))
            }
            add(warmup("Locker rollen", WARMUP_S - LEAD_IN_S - sumOf { it.durationS }, 50.0).copy(text = PREPARE_TEXT))
            addAll(allOut("1 min All-out", SPRINT_S, SPRINT_EXPECTED, SPRINT_RPM, TestPhase.SPRINT, SPRINT_TEXT))
            add(step("Aktive Erholung", RECOVERY_S - LEAD_IN_S, easy, StepKind.RECOVERY, TestPhase.RECOVERY, RECOVERY_TEXT))
            addAll(allOut("12 min Zeitfahren", TRIAL_S, TRIAL_EXPECTED, TRIAL_RPM, TestPhase.TRIAL, TRIAL_TEXT))
            add(step("Ausfahren", 300, easy, StepKind.COOLDOWN, TestPhase.COOLDOWN))
        }
        return Workout(
            id = "ftp-rpo-$ftpW-${config.warmupPct}-${config.cadenceShift}",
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
        val gradePct = physics.climbGradePct(watts, START_SPEED_MS)
        return ((gradePct * 2).roundToInt() / 2.0).coerceIn(0.0, START_GRADE_MAX)
    }

    private fun known(ftpW: Int): Int = if (ftpW > 0) ftpW else ASSUMED_FTP_W

    private fun step(name: String, seconds: Int, watts: Double, kind: StepKind, phase: TestPhase, text: String? = null) = WorkoutStep(
        name, seconds, start = PowerSpec.Watts(watts.roundToInt().toDouble()), kind = kind, hrPlus = false, text = text, testPhase = phase,
    )
}
