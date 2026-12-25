package de.ergcockpit.core.ftptest

import de.ergcockpit.core.domain.FreeLoad
import de.ergcockpit.core.physics.PhysicsParams
import de.ergcockpit.core.physics.SpeedModel
import de.ergcockpit.core.workout.WorkoutPlayer
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Parameter der Ganganpassung im Vorlauf (siehe [GearFit]).
 *
 * @param settleS so viele Sekunden schwingt der Trainer nach dem Wechsel aus dem ERG-Modus ein, erst danach wird gemessen
 * @param minWindowS kürzestes Messfenster, es gilt direkt nach dem Schalten
 * @param maxWindowS längstes Messfenster, es gilt bei gleichbleibendem Gang
 * @param minCadenceRpm langsamer oder …
 * @param minPowerW … schwächer getreten sagt die Leistung nichts über den Gang
 * @param maxCadenceRange größte Spanne der Trittfrequenz im Fenster in rpm
 * @param maxCadenceDrift größter Unterschied zwischen den Hälften des Fensters in rpm: Wer schneller wird, beschleunigt mit
 *   einem Teil der Leistung nur die Schwungmasse
 * @param maxLoadRange größte Spanne der auf gleiche Trittfrequenz umgerechneten Leistung als Anteil ihres Mittels
 * @param minGradePct kleinste und …
 * @param maxGradePct … größte Startsteigung, die von selbst eingestellt wird; reicht das nicht, muss der Fahrer schalten
 * @param tolerance so weit (als Anteil) darf die Leistung bei Zieltrittfrequenz von der erwarteten abweichen, bevor der Gang
 *   nicht mehr passt
 * @param applyS so viele Sekunden vor dem All-out geht die Startsteigung an den Trainer, zusammen mit dem Einzählen
 */
data class GearFitConfig(
    val settleS: Int = 4,
    val minWindowS: Int = 3,
    val maxWindowS: Int = 5,
    val minCadenceRpm: Double = 40.0,
    val minPowerW: Int = 10,
    val maxCadenceRange: Double = 5.0,
    val maxCadenceDrift: Double = 2.0,
    val maxLoadRange: Double = 0.6,
    val minGradePct: Double = -2.0,
    val maxGradePct: Double = 8.0,
    val tolerance: Double = 0.10,
    val applyS: Int = 5,
)

/** Passt der eingelegte Gang zum bevorstehenden All-out? */
enum class GearStatus {
    /** noch kein Gang erkannt */
    MEASURING,
    FITS,

    /** selbst die größte Startsteigung macht ihn nicht schwer genug */
    TOO_LIGHT,

    /** selbst die kleinste Startsteigung macht ihn nicht leicht genug */
    TOO_HEAVY,
}

/**
 * Stand des Vorlaufs für Anzeige und Protokoll.
 *
 * @param goal erwartete Leistung und Zieltrittfrequenz des All-outs
 * @param startGradePct Steigung, mit der er beginnt, samt Handkorrektur
 * @param expectedW Leistung, die diese Steigung im gemessenen Gang bei Zieltrittfrequenz verlangt; `null` ohne Messung
 * @param developmentM gemessene Entfaltung (Weg je Kurbelumdrehung) in m; `null` ohne Messung
 */
data class LeadIn(
    val goal: FreeLoad,
    val status: GearStatus,
    val startGradePct: Double,
    val expectedW: Int?,
    val developmentM: Double?,
)

/**
 * Stellt den Widerstand eines All-outs auf den eingelegten Gang ein.
 *
 * Im ERG-Modus ist der Gang gleichgültig, in der freien Fahrt bestimmt er die Leistung: Eine feste Startsteigung wäre in den
 * meisten Gängen viel zu leicht oder zu schwer, und eine Minute All-out lässt keine Zeit zum Suchen. FTMS meldet den Gang
 * nicht, er folgt aber aus den Messwerten: In der Ebene gehört zu jeder Leistung eine Geschwindigkeit, und Geschwindigkeit
 * durch Trittfrequenz ist der Weg je Kurbelumdrehung. Damit steht auch die Steigung fest, auf der die Zieltrittfrequenz genau
 * die erwartete Leistung verlangt.
 *
 * Gemessen wird bewusst nur in der Ebene, also bevor die Startsteigung anliegt: Dort überwiegt der Luftwiderstand, die
 * Leistung wächst fast mit der dritten Potenz der Geschwindigkeit, und ein Messfehler von 10 % verschiebt die Entfaltung nur
 * um 4 %. Mit welcher Masse der Trainer rechnet, ist ebenfalls fast gleichgültig. Der Fahrer rollt einfach weiter und kann bis
 * zuletzt schalten; nach wenigen Sekunden gleichmäßigen Tretens steht der neue Gang fest.
 */
class GearFit(private val goal: FreeLoad, private val physics: PhysicsParams, private val config: GearFitConfig = GearFitConfig()) {

    private class Second(val powerW: Double, val cadenceRpm: Double)

    private val level = SpeedModel(physics)
    private val goalRpm = goal.cadenceRpm ?: FtpTestProtocols.TRIAL_RPM
    private val window = ArrayDeque<Second>()
    private var age = 0
    private var offsetPct = 0.0

    /** gemessener Weg je Kurbelumdrehung in m; `null`, solange kein Gang erkannt ist */
    var developmentM: Double? = null
        private set

    /** Nimmt die Messwerte einer Sekunde auf, in der bei 0 % Steigung gefahren wurde. */
    fun add(powerW: Int?, cadenceRpm: Double?) {
        if (++age < config.settleS) return
        if (powerW == null || cadenceRpm == null || powerW < config.minPowerW || cadenceRpm < config.minCadenceRpm) {
            window.clear()
            return
        }
        window.addLast(Second(powerW.toDouble(), cadenceRpm))
        if (window.size > config.maxWindowS) window.removeFirst()
        // So viele Sekunden mitteln wie möglich; passen die älteren nicht dazu (Schalten, Antritt), genügen die letzten
        for (n in window.size downTo config.minWindowS) {
            val recent = window.takeLast(n)
            if (isSteady(recent)) {
                developmentM = level.steadyStateSpeed(recent.map { it.powerW }.average()) / (recent.map { it.cadenceRpm }.average() / 60.0)
                return
            }
        }
    }

    /** Nach einer Pause schwingt der Trainer neu ein; der erkannte Gang gilt weiter. */
    fun restart() {
        age = 0
        window.clear()
    }

    /** Handkorrektur der Startsteigung in Prozentpunkten; sie bleibt beim Schalten erhalten, solange der Trainer die Summe fahren kann. */
    fun adjust(deltaPct: Double) {
        offsetPct += (startGradePct + deltaPct).coerceIn(WorkoutPlayer.GRADE_MIN_PCT, WorkoutPlayer.GRADE_MAX_PCT) - startGradePct
    }

    /** Steigung, mit der der All-out beginnt; ohne erkannten Gang die des Plans. */
    val startGradePct: Double
        get() = (((developmentM?.let(::fittingGrade) ?: goal.gradePct) + offsetPct) * 10).roundToInt().div(10.0)
            .coerceIn(WorkoutPlayer.GRADE_MIN_PCT, WorkoutPlayer.GRADE_MAX_PCT)

    /** @param gradePct Steigung, sobald sie am Trainer anliegt; vorher gilt [startGradePct] */
    fun leadIn(gradePct: Double = startGradePct) = LeadIn(
        goal = goal,
        status = developmentM?.let(::status) ?: GearStatus.MEASURING,
        startGradePct = gradePct,
        expectedW = developmentM?.let { powerW(it, gradePct).roundToInt().coerceAtLeast(0) },
        developmentM = developmentM,
    )

    private fun isSteady(seconds: List<Second>): Boolean {
        val rpm = seconds.map { it.cadenceRpm }
        if (rpm.max() - rpm.min() > config.maxCadenceRange) return false
        val half = rpm.size / 2
        if (abs(rpm.takeLast(half).average() - rpm.take(half).average()) > config.maxCadenceDrift) return false
        val load = seconds.map { it.powerW / it.cadenceRpm.pow(LEVEL_EXPONENT) }
        return load.max() - load.min() <= config.maxLoadRange * load.average()
    }

    private fun speedMs(development: Double) = development * goalRpm / 60.0

    private fun powerW(development: Double, gradePct: Double) = physics.climbPowerW(speedMs(development), gradePct)

    private fun fittingGrade(development: Double) =
        physics.climbGradePct(goal.expectedW.toDouble(), speedMs(development)).coerceIn(config.minGradePct, config.maxGradePct)

    private fun status(development: Double): GearStatus {
        val share = powerW(development, fittingGrade(development)) / goal.expectedW
        return when {
            share < 1.0 - config.tolerance -> GearStatus.TOO_LIGHT
            share > 1.0 + config.tolerance -> GearStatus.TOO_HEAVY
            else -> GearStatus.FITS
        }
    }

    private companion object {
        /** So wächst die Leistung in der Ebene bei üblichem Rolltempo mit der Trittfrequenz: zwischen linear (Rollwiderstand) und kubisch (Luft) */
        const val LEVEL_EXPONENT = 2.5
    }
}
