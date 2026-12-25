package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutStep
import kotlin.math.max
import kotlin.math.roundToInt

enum class PlayerStatus { READY, RUNNING, PAUSED, FINISHED }

sealed interface PlayerEvent {
    /** Ein neuer Schritt beginnt (auch nach manuellem Sprung). */
    data class StepStarted(val index: Int, val manual: Boolean) : PlayerEvent

    /** Noch [secondsLeft] Sekunden bis zum Schrittwechsel oder – im letzten Schritt – bis zum Ende (5 … 1). */
    data class Countdown(val secondsLeft: Int) : PlayerEvent

    data object Finished : PlayerEvent
}

/**
 * Soll eines Schritts vom Anfang bis zum Ende inkl. Leistungskorrektur, in ganzen Watt. Anzeige und Stimme nehmen
 * beide diesen Wert, damit sie zum selben Zeitpunkt nie verschiedene Zahlen nennen. (Wer die Leistung nach der Ansage
 * noch ändert, sieht den neuen Wert in der Anzeige; die Stimme fängt deshalb nicht von vorn an.)
 */
data class StepTarget(val fromW: Int, val toW: Int)

/** Momentaufnahme des Players für Anzeige und Regelung. */
data class PlayerSnapshot(
    val status: PlayerStatus,
    val stepIndex: Int,
    val stepCount: Int,
    val step: WorkoutStep?,
    val elapsedInStepS: Int,
    /** aktuelle Schrittdauer inkl. Verlängerung; `null` bei offenem Schritt */
    val stepDurationS: Int?,
    val remainingInStepS: Int?,
    val totalElapsedS: Int,
    val totalRemainingS: Int?,
    /** Sollleistung laut Workout ohne Bias */
    val planTargetW: Double?,
    /** Sollleistung inkl. manuellem Bias – Eingang der HR+-Regelung */
    val baseTargetW: Double?,
    val nextStep: WorkoutStep?,
    val nextTargetW: Double?,
    val biasPercent: Double,
    val biasWatts: Double,
    /** Soll des laufenden Schritts inkl. Bias; `null` ohne ERG-Ziel */
    val stepTarget: StepTarget? = null,
    /** Index von [nextStep] – Schritte ohne Dauer sind übersprungen */
    val nextStepIndex: Int? = null,
    /** Soll des nächsten Schritts inkl. Bias; `null` ohne ERG-Ziel */
    val nextTarget: StepTarget? = null,
    /** Steigung des laufenden Schritts inkl. Handkorrektur; `null`, wenn er nicht gegen eine Steigung gefahren wird */
    val gradePct: Double? = null,
)

/**
 * Spielt ein strukturiertes Workout im Sekundentakt ab.
 *
 * Der Player kennt keine Uhr: [tick] schreibt genau eine Sekunde fort, wenn das Workout läuft.
 * Dadurch ist der Ablauf mit virtueller Zeit prüfbar und Pausen kosten keine Workout-Zeit.
 */
class WorkoutPlayer(val workout: Workout, var ftpW: Int) {

    private val steps = workout.steps
    private val extraSeconds = IntArray(steps.size)

    /** während der Fahrt eingestellte Steigung je Schritt; `null` = wie im Workout */
    private val setGradePct = arrayOfNulls<Double>(steps.size)

    var status: PlayerStatus = PlayerStatus.READY
        private set
    var stepIndex: Int = 0
        private set
    var elapsedInStepS: Int = 0
        private set
    var totalElapsedS: Int = 0
        private set

    /** Bias in Prozent der Sollleistung (wirkt auf alle Schritte außer den Testblöcken eines FTP-Tests) */
    var biasPercent: Double = 0.0
        private set

    /** Bias in Watt (wirkt wie [biasPercent]) */
    var biasWatts: Double = 0.0
        private set

    /** manuelle Sollleistung für offene Schritte (freier ERG-Modus) */
    var manualTargetW: Double? = null

    private val currentStep: WorkoutStep? get() = steps.getOrNull(stepIndex)

    fun stepDurationS(index: Int): Int = steps[index].durationS + extraSeconds[index]

    /**
     * Schritte ohne Dauer (0 s oder negativ) werden übersprungen, ohne eine Sekunde darin zu verbringen; die
     * Indizes bleiben die des Workouts, damit Anzeige und Aufzeichnung zueinander passen (Befund N2).
     */
    private fun playable(index: Int): Boolean = steps[index].openEnded || stepDurationS(index) > 0

    private fun nextPlayable(after: Int): Int? = (after + 1..steps.lastIndex).firstOrNull(::playable)

    fun start(): List<PlayerEvent> {
        if (status != PlayerStatus.READY) return emptyList()
        val first = nextPlayable(-1)
        if (first == null) {
            status = PlayerStatus.FINISHED
            return listOf(PlayerEvent.Finished)
        }
        status = PlayerStatus.RUNNING
        stepIndex = first
        return listOf(PlayerEvent.StepStarted(first, manual = false))
    }

    fun pause() {
        if (status == PlayerStatus.RUNNING) status = PlayerStatus.PAUSED
    }

    fun resume() {
        if (status == PlayerStatus.PAUSED) status = PlayerStatus.RUNNING
    }

    fun stop(): List<PlayerEvent> {
        if (status == PlayerStatus.FINISHED) return emptyList()
        status = PlayerStatus.FINISHED
        return listOf(PlayerEvent.Finished)
    }

    /** Schreibt eine Sekunde fort; ohne Wirkung, wenn pausiert oder beendet. */
    fun tick(): List<PlayerEvent> {
        if (status != PlayerStatus.RUNNING) return emptyList()
        val step = currentStep ?: return stop()
        elapsedInStepS++
        totalElapsedS++
        if (step.openEnded) return emptyList()
        val remaining = stepDurationS(stepIndex) - elapsedInStepS
        return when {
            remaining <= 0 -> advance(manual = false)
            remaining <= COUNTDOWN_SECONDS -> listOf(PlayerEvent.Countdown(remaining))
            else -> emptyList()
        }
    }

    /** Springt zum nächsten Schritt; im letzten Schritt endet das Workout. */
    fun skipForward(): List<PlayerEvent> {
        if (status == PlayerStatus.FINISHED || status == PlayerStatus.READY) return emptyList()
        return advance(manual = true)
    }

    /** Startet den laufenden Schritt neu; kurz nach Schrittbeginn geht es einen Schritt zurück. */
    fun skipBack(): List<PlayerEvent> {
        if (status == PlayerStatus.FINISHED || status == PlayerStatus.READY) return emptyList()
        if (elapsedInStepS <= RESTART_GRACE_SECONDS) {
            (stepIndex - 1 downTo 0).firstOrNull(::playable)?.let { stepIndex = it }
        }
        elapsedInStepS = 0
        return listOf(PlayerEvent.StepStarted(stepIndex, manual = true))
    }

    /** Springt direkt zu einem Schritt (z. B. zum Ausfahren nach einem FTP-Test). */
    fun jumpTo(index: Int): List<PlayerEvent> {
        if (status == PlayerStatus.FINISHED || status == PlayerStatus.READY) return emptyList()
        if (index !in steps.indices) return emptyList()
        stepIndex = if (playable(index)) index else nextPlayable(index) ?: return emptyList()
        elapsedInStepS = 0
        return listOf(PlayerEvent.StepStarted(stepIndex, manual = true))
    }

    /**
     * Verlängert (positiv) oder verkürzt (negativ) den laufenden Schritt.
     * Beim Verkürzen bleiben mindestens [MIN_REMAINING_SECONDS] Sekunden Restzeit.
     */
    fun adjustCurrentStep(deltaSeconds: Int) {
        val step = currentStep ?: return
        if (step.openEnded || status == PlayerStatus.FINISHED) return
        val current = stepDurationS(stepIndex)
        val minimum = max(1, elapsedInStepS + MIN_REMAINING_SECONDS)
        val target = max(minimum, current + deltaSeconds)
        // Liegt die Restzeit schon unter dem Minimum, wird nicht weiter verkürzt.
        val newDuration = if (deltaSeconds < 0 && current < minimum) current else target
        extraSeconds[stepIndex] = newDuration - step.durationS
    }

    /** Kürzt den laufenden Schritt auf höchstens [seconds] Restzeit; verlängert nie. */
    fun shortenTo(seconds: Int) {
        val step = currentStep ?: return
        if (step.openEnded || status == PlayerStatus.READY || status == PlayerStatus.FINISHED) return
        if (stepDurationS(stepIndex) - elapsedInStepS > seconds) extraSeconds[stepIndex] = elapsedInStepS + seconds - step.durationS
    }

    /** Stellt die Steigung des laufenden Schritts ein (Zehntel Prozent); ohne Wirkung, wenn er nicht gegen eine Steigung gefahren wird. */
    fun setGrade(pct: Double) {
        if (currentStep?.free != null) setGradePct[stepIndex] = ((pct * 10).roundToInt() / 10.0).coerceIn(GRADE_MIN_PCT, GRADE_MAX_PCT)
    }

    /** Verstellt die Steigung des laufenden Schritts um [deltaPct]. */
    fun adjustGrade(deltaPct: Double) {
        gradePct(stepIndex)?.let { setGrade(it + deltaPct) }
    }

    /** Steigung des Schritts [index]; `null`, wenn er nicht gegen eine Steigung gefahren wird. */
    fun gradePct(index: Int): Double? =
        steps.getOrNull(index)?.free?.let { setGradePct[index] ?: it.gradePct.coerceIn(GRADE_MIN_PCT, GRADE_MAX_PCT) }

    fun adjustBiasPercent(delta: Double) {
        biasPercent = (biasPercent + delta).coerceIn(-50.0, 50.0)
    }

    fun adjustBiasWatts(delta: Double) {
        biasWatts = (biasWatts + delta).coerceIn(-300.0, 300.0)
    }

    fun resetBias() {
        biasPercent = 0.0
        biasWatts = 0.0
    }

    fun snapshot(): PlayerSnapshot {
        val step = currentStep
        val duration = step?.takeIf { !it.openEnded }?.let { stepDurationS(stepIndex) }
        val remainingInStep = duration?.let { max(0, it - elapsedInStepS) }
        val laterOpen = steps.drop(stepIndex + 1).any { it.openEnded }
        val totalRemaining = if (step == null || status == PlayerStatus.FINISHED) {
            0
        } else if (remainingInStep == null || laterOpen) {
            null
        } else {
            remainingInStep + (stepIndex + 1..steps.lastIndex).sumOf { max(0, stepDurationS(it)) }
        }
        val plan = step?.let { planTarget(it, stepIndex, elapsedInStepS.toDouble()) }
        val nextIndex = nextPlayable(stepIndex)
        val next = nextIndex?.let { steps[it] }
        return PlayerSnapshot(
            status = status,
            stepIndex = stepIndex,
            stepCount = steps.size,
            step = step,
            elapsedInStepS = elapsedInStepS,
            stepDurationS = duration,
            remainingInStepS = remainingInStep,
            totalElapsedS = totalElapsedS,
            totalRemainingS = totalRemaining,
            planTargetW = plan,
            baseTargetW = plan?.let { withBias(step, it) },
            nextStep = next,
            nextTargetW = nextIndex?.let { targetAt(it) },
            biasPercent = biasPercent,
            biasWatts = biasWatts,
            stepTarget = step?.let { targetRange(stepIndex) },
            nextStepIndex = nextIndex,
            nextTarget = nextIndex?.let(::targetRange),
            gradePct = gradePct(stepIndex),
        )
    }

    /** Soll des Schritts [index] von Anfang bis Ende inkl. Bias; `null` ohne ERG-Ziel oder bei unbrauchbaren Werten. */
    fun targetRange(index: Int): StepTarget? {
        val from = targetAt(index)?.takeIf { it.isFinite() } ?: return null
        val to = targetAt(index, atEnd = true)?.takeIf { it.isFinite() } ?: return null
        return StepTarget(from.roundToInt(), to.roundToInt())
    }

    /** Soll des Schritts [index] am Anfang oder – [atEnd] – am Ende, inkl. Bias; `null` ohne ERG-Ziel. */
    fun targetAt(index: Int, atEnd: Boolean = false): Double? {
        val step = steps.getOrNull(index) ?: return null
        val at = if (atEnd) stepDurationS(index).toDouble() else 0.0
        return planTarget(step, index, at)?.let { withBias(step, it) }
    }

    /**
     * Soll des Schritts nach [elapsedS] Sekunden. Rampen laufen so, dass die erste Sekunde den Anfangs- und die
     * letzte Sekunde den Endwert bekommt (250 → 150 W über 120 s: erste Sekunde 250, letzte 150, Mittel 200);
     * vorher endete die Rampe eine Stufe vor dem Ziel (Befund N2).
     */
    private fun planTarget(step: WorkoutStep, index: Int, elapsedS: Double): Double? {
        if (step.openEnded && manualTargetW != null) return manualTargetW
        val duration = stepDurationS(index)
        val at = if (step.isRamp && duration > 1) elapsedS * duration / (duration - 1) else elapsedS
        return step.targetW(at, ftpW, duration)
    }

    /** Das Soll eines Testblocks liegt fest, sonst wäre das Ergebnis nicht vergleichbar. */
    private fun withBias(step: WorkoutStep, planW: Double): Double =
        if (step.testPhase?.scored == true) planW else max(0.0, planW * (1.0 + biasPercent / 100.0) + biasWatts)

    private fun advance(manual: Boolean): List<PlayerEvent> {
        val next = nextPlayable(stepIndex)
        if (next == null) {
            status = PlayerStatus.FINISHED
            return listOf(PlayerEvent.Finished)
        }
        stepIndex = next
        elapsedInStepS = 0
        return listOf(PlayerEvent.StepStarted(stepIndex, manual))
    }

    companion object {
        const val COUNTDOWN_SECONDS = 5
        const val RESTART_GRACE_SECONDS = 5
        const val MIN_REMAINING_SECONDS = 5

        /** Grenzen der Steigung, mit der der Trainer belastet wird */
        const val GRADE_MIN_PCT = -5.0
        const val GRADE_MAX_PCT = 15.0
    }
}
