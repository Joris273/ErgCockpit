package de.ergcockpit.core.ftptest

import de.ergcockpit.core.domain.FtpTestKind
import de.ergcockpit.core.domain.PLAUSIBLE_FTP_W
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.engine.RideSample
import kotlin.math.roundToInt

/** Formeln der beiden Tests. Gerundet wird erst die FTP, Halbe nach oben (225,5 → 226). */
object FtpFormulas {

    /** anaerober Abzug des RPO-Tests in % der Minutenleistung */
    const val RPO_DEDUCTION_PCT = 5.0

    /** Anteil der besten Minute, der im Stufentest als FTP gilt */
    const val RAMP_FRACTION = 0.75

    fun anaerobicDeductionW(p1W: Double): Double = p1W * RPO_DEDUCTION_PCT / 100.0

    fun deductionPctOfP12(p1W: Double, p12W: Double): Double = 100.0 * anaerobicDeductionW(p1W) / p12W

    fun rpoFtpW(p1W: Double, p12W: Double): Int = (p12W - anaerobicDeductionW(p1W)).roundToInt()

    fun rampFtpW(bestMinuteW: Double): Int = (RAMP_FRACTION * bestMinuteW).roundToInt()
}

/**
 * Grund, aus dem ein Test keine FTP liefert.
 *
 * @property incomplete der Test wurde nicht zu Ende gefahren (sonst: zu Ende, aber unbrauchbar)
 */
enum class TestFault(val incomplete: Boolean, val text: String) {
    SPRINT_INCOMPLETE(true, "Die 60 Sekunden All-out wurden nicht vollständig gefahren."),
    TRIAL_INCOMPLETE(true, "Die 12 Minuten wurden nicht vollständig gefahren."),
    RAMP_TOO_SHORT(true, "Die Rampe dauerte keine 60 Sekunden."),
    INTERRUPTED(false, "Der Testblock war durch eine Pause unterbrochen."),
    MISSING_POWER(false, "Im Testblock fehlen zu viele Leistungswerte."),
    IMPLAUSIBLE(false, "Die berechnete FTP liegt außerhalb von ${PLAUSIBLE_FTP_W.first} bis ${PLAUSIBLE_FTP_W.last} W."),
}

/** Einschränkung, mit der ein gültiges Ergebnis zu lesen ist. */
enum class TestNote(val text: String) {
    SHORT_RECOVERY("Die Erholung war kürzer als 20 Minuten. Die Formel setzt volle Erholung voraus, die FTP kann zu niedrig ausfallen."),
    WEAK_SPRINT("Die Minute war nicht stärker als die 12 Minuten. War sie nicht voll gefahren, fällt die FTP zu hoch aus."),
    RAMP_BIAS("Bei hoher anaerober Kapazität fällt der Stufentest leicht höher aus als der RPO 1–12."),
}

/**
 * Ergebnis eines FTP-Tests. Während der Fahrt ist es der Zwischenstand: Die noch offenen Testblöcke stehen dann als
 * [TestFault] mit `incomplete` darin, und [ftpW] ist die Hochrechnung aus dem bisher Gefahrenen.
 */
sealed interface FtpTestResult {
    val kind: FtpTestKind

    /** berechnete FTP in ganzen Watt; `null`, solange die Grundlage fehlt */
    val ftpW: Int?
    val faults: List<TestFault>
    val notes: List<TestNote>

    /** Nur dann darf die FTP übernommen werden. */
    val valid: Boolean get() = ftpW != null && faults.isEmpty()
}

/**
 * @param p1W mittlere Leistung der Minute
 * @param p12W mittlere Leistung der zwölf Minuten
 * @param recoveryS gefahrene Erholung zwischen den Blöcken
 */
data class RpoResult(
    val p1W: Double?,
    val p12W: Double?,
    val recoveryS: Int,
    override val ftpW: Int?,
    override val faults: List<TestFault>,
    override val notes: List<TestNote>,
) : FtpTestResult {
    override val kind get() = FtpTestKind.RPO
    val deductionW: Double? get() = p1W?.let(FtpFormulas::anaerobicDeductionW)
    val deductionPctOfP12: Double?
        get() = if (p1W != null && p12W != null && p12W > 0) FtpFormulas.deductionPctOfP12(p1W, p12W) else null
}

/**
 * @param bestMinuteW bestes gleitendes 60-s-Mittel der Rampe
 * @param stage zuletzt begonnene Stufe (ab 1)
 * @param stageW Soll dieser Stufe
 */
data class RampResult(
    val bestMinuteW: Double?,
    val stage: Int?,
    val stageW: Int?,
    override val ftpW: Int?,
    override val faults: List<TestFault>,
    override val notes: List<TestNote>,
) : FtpTestResult {
    override val kind get() = FtpTestKind.RAMP
}

/**
 * Wertet einen FTP-Test aus den Sekundenwerten aus. Dieselbe Rechnung gilt während der Fahrt und später in der Analyse.
 *
 * Fehlende Leistungswerte (Funkloch) zählen wie in [de.ergcockpit.core.metrics.PowerMetrics] nicht mit, gemeldete 0 W
 * dagegen schon. Fehlen mehr als [MAX_MISSING] eines Blocks oder wurde er länger als [MAX_PAUSE_MS] unterbrochen, ist
 * das Ergebnis ungültig.
 */
object FtpTestEvaluator {

    const val MAX_MISSING = 0.10
    const val MAX_PAUSE_MS = 5_000L
    private const val WINDOW_S = 60

    /** `null`, wenn [workout] kein FTP-Test ist. */
    fun evaluate(workout: Workout, samples: List<RideSample>): FtpTestResult? = when (workout.ftpTest) {
        FtpTestKind.RPO -> rpo(workout, samples)
        FtpTestKind.RAMP -> ramp(workout, samples)
        null -> null
    }

    private fun rpo(workout: Workout, samples: List<RideSample>): RpoResult {
        val sprint = phase(workout, samples, TestPhase.SPRINT).take(FtpTestProtocols.SPRINT_S)
        val trial = phase(workout, samples, TestPhase.TRIAL).take(FtpTestProtocols.TRIAL_S)
        // Zur Erholung zählt alles zwischen den Blöcken, auch der Vorlauf vor den zwölf Minuten
        val sprintAt = workout.steps.indexOfFirst { it.testPhase == TestPhase.SPRINT }
        val trialAt = workout.steps.indexOfFirst { it.testPhase == TestPhase.TRIAL }
        val recoveryS = samples.count { it.stepIndex in sprintAt + 1 until trialAt }
        val p1 = meanW(sprint)
        val p12 = meanW(trial)
        val sprintDone = sprint.size == FtpTestProtocols.SPRINT_S
        val ftp = if (sprintDone && p1 != null && p12 != null) FtpFormulas.rpoFtpW(p1, p12) else null
        val blocks = listOf(sprint to FtpTestProtocols.SPRINT_S, trial to FtpTestProtocols.TRIAL_S)
        val faults = buildList {
            if (!sprintDone) add(TestFault.SPRINT_INCOMPLETE)
            if (trial.size < FtpTestProtocols.TRIAL_S) add(TestFault.TRIAL_INCOMPLETE)
            if (blocks.any { (block, _) -> pausedMs(block) > MAX_PAUSE_MS }) add(TestFault.INTERRUPTED)
            if (blocks.any { (block, seconds) -> block.count { it.powerW == null } > MAX_MISSING * seconds }) add(TestFault.MISSING_POWER)
            if (ftp != null && ftp !in PLAUSIBLE_FTP_W) add(TestFault.IMPLAUSIBLE)
        }
        val notes = buildList {
            if (trial.isNotEmpty() && recoveryS < FtpTestProtocols.RECOVERY_S) add(TestNote.SHORT_RECOVERY)
            if (p1 != null && p12 != null && p1 <= p12) add(TestNote.WEAK_SPRINT)
        }
        return RpoResult(p1, p12, recoveryS, ftp, faults, notes)
    }

    private fun ramp(workout: Workout, samples: List<RideSample>): RampResult {
        val ramp = phase(workout, samples, TestPhase.RAMP)
        val best = bestMinute(ramp)
        val ftp = best?.let { FtpFormulas.rampFtpW(it.meanW) }
        val paused = pausedMs(if (best != null) ramp.subList(0, best.endIndex + 1) else ramp) > MAX_PAUSE_MS
        // Nach der besten Minute darf kaum etwas fehlen, sonst ist die wirklich beste vielleicht unbemerkt geblieben
        val missedAfter = ramp.drop((best?.endIndex ?: -1) + 1).count { it.powerW == null }
        val faults = buildList {
            if (ramp.size < WINDOW_S) add(TestFault.RAMP_TOO_SHORT)
            if (paused) add(TestFault.INTERRUPTED)
            if (missedAfter > MAX_MISSING * WINDOW_S || (best == null && ramp.size >= WINDOW_S && !paused)) add(TestFault.MISSING_POWER)
            if (ftp != null && ftp !in PLAUSIBLE_FTP_W) add(TestFault.IMPLAUSIBLE)
        }
        val last = ramp.lastOrNull()?.stepIndex
        return RampResult(
            bestMinuteW = best?.meanW,
            stage = last?.let { l -> workout.steps.take(l + 1).count { it.testPhase == TestPhase.RAMP } },
            stageW = last?.let { workout.steps[it].targetW(0.0, 0)?.roundToInt() },
            ftpW = ftp,
            faults = faults,
            notes = listOf(TestNote.RAMP_BIAS),
        )
    }

    internal class Window(val meanW: Double, val endIndex: Int)

    /**
     * Bestes Mittel über 60 aufeinanderfolgende Sekunden, unabhängig von den Stufengrenzen. Ein Fenster zählt nicht
     * über eine Pause hinweg und nicht mit mehr als [MAX_MISSING] fehlenden Werten.
     */
    internal fun bestMinute(samples: List<RideSample>): Window? {
        var best: Window? = null
        var start = 0
        var sum = 0L
        var known = 0
        for (i in samples.indices) {
            if (i > 0 && pauseMs(samples[i - 1], samples[i]) > MAX_PAUSE_MS) {
                start = i
                sum = 0L
                known = 0
            }
            if (i - start == WINDOW_S) {
                samples[start].powerW?.let { sum -= it; known-- }
                start++
            }
            samples[i].powerW?.let { sum += it; known++ }
            if (i - start == WINDOW_S - 1 && WINDOW_S - known <= MAX_MISSING * WINDOW_S) {
                val mean = sum.toDouble() / known
                if (best == null || mean > best.meanW) best = Window(mean, i)
            }
        }
        return best
    }

    private fun phase(workout: Workout, samples: List<RideSample>, phase: TestPhase) =
        samples.filter { workout.steps.getOrNull(it.stepIndex)?.testPhase == phase }

    private fun meanW(block: List<RideSample>): Double? = block.mapNotNull { it.powerW }.takeIf { it.isNotEmpty() }?.average()

    /** Zeit zwischen zwei Sekundenwerten, die nicht aufgezeichnet wurde */
    private fun pauseMs(a: RideSample, b: RideSample): Long = b.timeMs - a.timeMs - 1000L

    /** Summe der Pausen eines Blocks; das Zittern des Sekundentakts zählt nicht */
    private fun pausedMs(block: List<RideSample>): Long =
        block.zipWithNext(::pauseMs).filter { it >= 1000L }.sum()
}

/**
 * Stand eines laufenden FTP-Tests für das Cockpit.
 *
 * @param previousFtpW FTP beim Start des Tests, Bezug für den Vergleich auch nach einer Übernahme
 * @param finished die Testblöcke sind vorbei, [result] ist das Endergebnis
 * @param stopInS der Fahrer hat aufgehört zu treten: So viele Sekunden bleiben, bis die Rampe von selbst endet
 * @param lead Gang und Startsteigung, solange der Vorlauf vor einem All-out läuft
 */
data class FtpTestProgress(
    val phase: TestPhase,
    val result: FtpTestResult,
    val previousFtpW: Int,
    val finished: Boolean,
    val stopInS: Int? = null,
    val lead: LeadIn? = null,
)
