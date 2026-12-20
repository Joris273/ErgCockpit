package de.ergcockpit.core.control

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Einstellungen der HR+-Regelung.
 *
 * @param limitBpm Obergrenze der Herzfrequenz
 * @param smoothingSeconds Länge des gleitenden HF-Mittelwerts
 * @param deadbandBpm Totzone oberhalb der Grenze, in der noch nicht gedrosselt wird
 * @param stepDownW kleinster Drosselschritt
 * @param maxStepDownW größter Drosselschritt (bei deutlicher Überschreitung)
 * @param stepDownIntervalS Mindestabstand zwischen zwei Drosselschritten
 * @param recoverBufferBpm Puffer unter der Grenze, ab dem wieder angehoben werden darf
 * @param recoverStableS so lange muss die HF stabil unter dem Puffer liegen
 * @param stepUpW kleinster Schritt beim Anheben
 * @param maxStepUpW größter Anhebeschritt (bei deutlichem Abstand zur Grenze)
 * @param stepUpIntervalS Mindestabstand zwischen zwei Anhebeschritten
 * @param floorWatts absolute Untergrenze der Sollleistung
 * @param floorFraction Untergrenze als Anteil der Original-Sollleistung; es gilt der höhere Wert
 * @param sensorTimeoutS nach so vielen Sekunden ohne gültige HF friert der Regler ein
 * @param boostCeilingW bis zu dieser Leistung darf HR+ über das Workout-Soll hinaus anheben, um die HF an
 *   der Grenze zu halten; `null` = nie über das Workout-Soll (reiner Deckel)
 * @param boostSettleS so lange nach einem Sprung des Workout-Solls wird nicht über das Soll angehoben: die
 *   Herzfrequenz braucht diese Zeit, um auf die neue Leistung zu antworten
 */
data class HrPlusConfig(
    val limitBpm: Int = 145,
    val smoothingSeconds: Int = 8,
    val deadbandBpm: Double = 0.5,
    val stepDownW: Double = 3.0,
    val maxStepDownW: Double = 5.0,
    val stepDownIntervalS: Int = 12,
    val recoverBufferBpm: Double = 3.0,
    val recoverStableS: Int = 20,
    val stepUpW: Double = 2.0,
    val maxStepUpW: Double = 4.0,
    val stepUpIntervalS: Int = 20,
    val floorWatts: Double = 80.0,
    val floorFraction: Double = 0.60,
    val sensorTimeoutS: Int = 5,
    val boostCeilingW: Double? = null,
    val boostSettleS: Int = 45,
    /** Zeitraum für die Steigung der geglätteten HF (Trendprüfung) */
    val trendSeconds: Int = 15,
    /** fällt die HF schneller als das (bpm/s), wartet der Regler ab, statt weiter zu drosseln … */
    val fallingSlopeBpmS: Double = 0.08,
    /** … sofern sie höchstens so weit über der Grenze liegt */
    val anticipationBandBpm: Double = 3.0,
    /** steigt die HF schneller als das (bpm/s), wird nicht angehoben */
    val risingSlopeBpmS: Double = 0.05,
    /** ab dieser Änderung des Workout-Solls von einer Sekunde zur nächsten gilt sie als Intervallwechsel */
    val stepJumpW: Double = 5.0,
)

enum class LimiterState {
    /** Regelung abgeschaltet */
    OFF,

    /** aktiv, kein Eingriff nötig */
    IDLE,

    /** Sollleistung wird schrittweise gesenkt */
    REDUCING,

    /** gedrosselt, HF im Zielkorridor – Leistung bleibt stehen */
    HOLDING,

    /** Leistung wird langsam zurückgeführt */
    RECOVERING,

    /** Leistung liegt über dem Workout-Soll, um die HF an die Grenze heranzuführen */
    BOOSTING,

    /** Leistungs-Obergrenze erreicht, weiteres Anheben nicht möglich */
    AT_CEILING,

    /** Untergrenze erreicht, weitere Drosselung nicht möglich */
    AT_FLOOR,

    /** kein gültiges Messsignal – letzter Stand wird gehalten */
    FROZEN,
}

data class HrPlusOutput(
    /** Eingriff in W: positiv = gedrosselt, negativ = über das Workout-Soll angehoben */
    val reductionW: Double,
    val state: LimiterState,
    /** geglättete Herzfrequenz oder `null` ohne Signal */
    val smoothedHr: Double?,
    /** in dieser Sekunde geltende Untergrenze der Sollleistung */
    val floorW: Double,
)

/**
 * Gedämpfter Schrittregler, der die Herzfrequenz über die ERG-Sollleistung an der Grenze hält: Er senkt
 * die Leistung, wenn die geglättete Herzfrequenz die Grenze überschreitet, und hebt sie wieder an, sobald
 * die Herzfrequenz stabil oder fallend unter dem Puffer liegt – mit [HrPlusConfig.boostCeilingW] auch über
 * das Workout-Soll hinaus.
 *
 * Schwingungsfreiheit trotz 20–45 s HF-Trägheit entsteht durch drei Dinge: kleine Schritte in
 * festen Abständen, eine Hysterese zwischen Drossel- und Anhebeschwelle, die größer ist als die
 * HF-Wirkung eines Schritts, und eine Trendprüfung – fällt die HF bereits, wartet der Regler ab,
 * statt weiter zu drosseln.
 *
 * Erwartet einen Aufruf je Sekunde mit bereits gefilterter Herzfrequenz (siehe [HrSpikeFilter]).
 */
class HrPlusController(var config: HrPlusConfig = HrPlusConfig()) {

    private val window = ArrayDeque<Double>()
    private val trend = ArrayDeque<Double>()
    private var missingSeconds = 0
    private var sinceStepDown = Int.MAX_VALUE / 2
    private var sinceStepUp = Int.MAX_VALUE / 2
    private var stableUnderSeconds = 0
    private var sinceJump = Int.MAX_VALUE / 2
    private var lastBase: Double? = null

    /** aktueller Eingriff in W: positiv = gedrosselt, negativ = angehoben */
    var reductionW: Double = 0.0
        private set

    /** Sekunden, in denen HR+ die Sollleistung verändert hat (gedrosselt oder angehoben) */
    var throttledSeconds: Int = 0
        private set

    /** größte Drosselung der Einheit in W */
    var peakReductionW: Double = 0.0
        private set

    fun reset() {
        window.clear()
        trend.clear()
        missingSeconds = 0
        sinceStepDown = Int.MAX_VALUE / 2
        sinceStepUp = Int.MAX_VALUE / 2
        stableUnderSeconds = 0
        sinceJump = Int.MAX_VALUE / 2
        lastBase = null
        reductionW = 0.0
        throttledSeconds = 0
        peakReductionW = 0.0
    }

    /**
     * Ein Regelschritt (1 s).
     *
     * @param baseTargetW Original-Sollleistung des Workouts inkl. manuellem Bias; `null` ohne ERG-Ziel
     * @param hr gefilterte Herzfrequenz dieser Sekunde oder `null`
     * @param active `true`, wenn HR+ für diesen Abschnitt eingeschaltet ist
     * @param pedaling `false`, wenn nicht (oder weit unter Soll) getreten wird: dann wird nie angehoben und
     *   eine Anhebung über das Workout-Soll fällt weg – eine sinkende Herzfrequenz im Stand ist kein Regelgrund
     */
    fun update(baseTargetW: Double?, hr: Double?, active: Boolean, pedaling: Boolean = true): HrPlusOutput {
        val cfg = config
        val smoothed = smooth(hr, cfg)
        if (sinceStepDown < Int.MAX_VALUE / 2) sinceStepDown++
        if (sinceStepUp < Int.MAX_VALUE / 2) sinceStepUp++
        if (sinceJump < Int.MAX_VALUE / 2) sinceJump++

        if (!active || baseTargetW == null) {
            reductionW = 0.0
            stableUnderSeconds = 0
            lastBase = baseTargetW
            return HrPlusOutput(0.0, LimiterState.OFF, smoothed, baseTargetW ?: 0.0)
        }

        val floor = min(baseTargetW, max(cfg.floorWatts, baseTargetW * cfg.floorFraction))
        val maxReduction = max(0.0, baseTargetW - floor)
        val maxBoost = cfg.boostCeilingW?.let { max(0.0, it - baseTargetW) } ?: 0.0

        // Neues Intervall: liegt das neue Soll ohnehin unter der bisher gedrosselten Leistung,
        // ist die alte Drosselung gegenstandslos.
        lastBase?.let { previous ->
            if (reductionW > 0.0 && baseTargetW <= previous - reductionW + 1e-9 && baseTargetW < previous) reductionW = 0.0
            // Eine Anhebung gilt nur für den Abschnitt, in dem sie entstanden ist: Nach einem Sprung des
            // Workout-Solls (nicht bei Rampen) beginnt der Regler wieder beim Soll.
            if (abs(baseTargetW - previous) > config.stepJumpW) {
                if (reductionW < 0.0) reductionW = 0.0
                sinceJump = 0
                stableUnderSeconds = 0
            }
        }
        lastBase = baseTargetW
        reductionW = reductionW.coerceIn(-maxBoost, maxReduction)
        if (!pedaling) {
            stableUnderSeconds = 0
            if (reductionW < 0.0) reductionW = 0.0
        }

        val state: LimiterState
        if (smoothed == null || missingSeconds > 0) {
            // Ohne frischen Messwert wird nichts verändert: weder drosseln noch anheben.
            stableUnderSeconds = 0
            // Ohne Messwert nie blind über dem Workout-Soll bleiben
            if (missingSeconds > cfg.sensorTimeoutS && reductionW < 0.0) reductionW = 0.0
            state = when {
                reductionW == 0.0 -> LimiterState.IDLE
                missingSeconds > cfg.sensorTimeoutS -> LimiterState.FROZEN
                else -> LimiterState.HOLDING
            }
        } else {
            val excess = smoothed - cfg.limitBpm
            val slope = slopePerSecond()
            when {
                excess > cfg.deadbandBpm -> {
                    stableUnderSeconds = 0
                    val alreadyFalling = slope < -config.fallingSlopeBpmS && excess < config.anticipationBandBpm
                    if (reductionW >= maxReduction - 1e-9) {
                        state = LimiterState.AT_FLOOR
                    } else if (sinceStepDown >= cfg.stepDownIntervalS && !alreadyFalling) {
                        val step = (cfg.stepDownW * (1.0 + excess / 4.0))
                            .coerceIn(cfg.stepDownW, max(cfg.stepDownW, cfg.maxStepDownW))
                        reductionW = min(maxReduction, reductionW + step)
                        sinceStepDown = 0
                        state = LimiterState.REDUCING
                    } else {
                        state = if (alreadyFalling) LimiterState.HOLDING else LimiterState.REDUCING
                    }
                }

                excess < -cfg.recoverBufferBpm && reductionW > -maxBoost + 1e-9 -> {
                    if (pedaling) stableUnderSeconds++
                    val rising = slope > config.risingSlopeBpmS
                    // Über das Workout-Soll hinaus erst, wenn die HF auf den Abschnitt antworten konnte
                    val settled = reductionW > 0.0 || sinceJump >= cfg.boostSettleS
                    if (stableUnderSeconds >= cfg.recoverStableS && settled &&
                        sinceStepUp >= cfg.stepUpIntervalS &&
                        sinceStepDown >= cfg.stepUpIntervalS && !rising
                    ) {
                        // Je weiter die HF unter dem Puffer liegt, desto größer der Schritt
                        val gap = -excess - cfg.recoverBufferBpm
                        val step = (cfg.stepUpW * (1.0 + gap / 4.0)).coerceIn(cfg.stepUpW, max(cfg.stepUpW, cfg.maxStepUpW))
                        // Beim Zurückführen einer Drosselung zunächst nur bis zum Workout-Soll
                        val lowest = if (reductionW > 0.0) 0.0 else -maxBoost
                        reductionW = max(lowest, reductionW - step)
                        sinceStepUp = 0
                    }
                    state = when {
                        reductionW > 0.0 -> LimiterState.RECOVERING
                        reductionW < 0.0 -> LimiterState.BOOSTING
                        else -> LimiterState.IDLE
                    }
                }

                excess < -cfg.recoverBufferBpm && maxBoost > 0.0 -> {
                    stableUnderSeconds = 0
                    state = LimiterState.AT_CEILING
                }

                else -> {
                    stableUnderSeconds = 0
                    state = if (reductionW != 0.0) LimiterState.HOLDING else LimiterState.IDLE
                }
            }
        }

        if (reductionW != 0.0) throttledSeconds++
        peakReductionW = max(peakReductionW, reductionW)
        return HrPlusOutput(reductionW, state, smoothed, floor)
    }

    private fun smooth(hr: Double?, cfg: HrPlusConfig): Double? {
        if (hr == null || !hr.isFinite()) {
            missingSeconds++
            if (missingSeconds > cfg.sensorTimeoutS) {
                window.clear()
                trend.clear()
            }
        } else {
            missingSeconds = 0
            window.addLast(hr)
        }
        val size = cfg.smoothingSeconds.coerceAtLeast(1)
        while (window.size > size) window.removeFirst()
        // Erst regeln, wenn das Fenster zur Hälfte gefüllt ist.
        if (window.size < (size + 1) / 2) return null
        val mean = window.sum() / window.size
        trend.addLast(mean)
        while (trend.size > config.trendSeconds + 1) trend.removeFirst()
        return mean
    }

    /** Steigung der geglätteten HF in bpm/s über die letzten [HrPlusConfig.trendSeconds] Sekunden. */
    private fun slopePerSecond(): Double {
        if (trend.size < 6) return 0.0
        return (trend.last() - trend.first()) / (trend.size - 1)
    }
}
