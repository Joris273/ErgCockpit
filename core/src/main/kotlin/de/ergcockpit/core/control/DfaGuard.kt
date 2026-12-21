package de.ergcockpit.core.control

import de.ergcockpit.core.dsp.robust.Alpha1Quality
import kotlin.math.max
import kotlin.math.min

/**
 * Einstellungen des DFA-a1-Wächters für lange Grundlageneinheiten.
 *
 * @param targetAlpha Zielwert; darunter wird gedrosselt
 * @param hysteresis erst oberhalb von `targetAlpha + hysteresis` wird wieder angehoben
 * @param stableLowS so lange muss DFA a1 unter dem Ziel liegen, bevor gedrosselt wird
 * @param stableHighS so lange muss DFA a1 über Ziel + Hysterese liegen, bevor angehoben wird
 * @param freezeOnRhythmDominance Fenster mit „Atemrhythmus dominiert“ frieren den Stand ein statt mitzuzählen:
 *   die Atemschwingung drückt α1 nach unten, in lockeren Fahrten (beispiel.fit: Median 0,64 in Z1) würde der
 *   Wächter sonst fälschlich drosseln (Befund H3)
 */
data class DfaGuardConfig(
    val targetAlpha: Double = 0.75,
    val hysteresis: Double = 0.05,
    val stableLowS: Int = 60,
    val stepDownW: Double = 3.0,
    val stepDownIntervalS: Int = 30,
    val stableHighS: Int = 120,
    val stepUpW: Double = 2.0,
    val stepUpIntervalS: Int = 45,
    val freezeOnRhythmDominance: Boolean = true,
)

data class DfaGuardOutput(val reductionW: Double, val state: LimiterState)

/**
 * Drosselt nach demselben sanften Prinzip wie HR+, wenn der gleitende 2-Minuten-DFA-a1 stabil
 * unter den Zielwert fällt. Bei Qualität „ungültig“ oder fehlendem Wert bleibt der Stand
 * eingefroren – ein unzuverlässiger DFA-Wert darf die Leistung nie verändern. Ebenso bei dominierendem
 * Atemrhythmus ([DfaGuardConfig.freezeOnRhythmDominance]). Sonst zählt „eingeschränkt“ mit (z. B. gekrümmte
 * log-log-Gerade, die fast jedes Fenster unter Last betrifft).
 */
class DfaGuard(var config: DfaGuardConfig = DfaGuardConfig()) {

    private var lowSeconds = 0
    private var highSeconds = 0
    private var sinceStepDown = Int.MAX_VALUE / 2
    private var sinceStepUp = Int.MAX_VALUE / 2

    var reductionW: Double = 0.0
        private set

    var throttledSeconds: Int = 0
        private set

    fun reset() {
        lowSeconds = 0
        highSeconds = 0
        sinceStepDown = Int.MAX_VALUE / 2
        sinceStepUp = Int.MAX_VALUE / 2
        reductionW = 0.0
        throttledSeconds = 0
    }

    /**
     * Ein Regelschritt (1 s).
     *
     * @param alpha1 aktueller (vorläufiger) DFA-a1-Wert oder `null`
     * @param quality Qualität seines Fensters oder `null`
     * @param maxReductionW noch verfügbarer Spielraum bis zur Untergrenze
     * @param active `true`, wenn der Wächter eingeschaltet ist
     * @param rhythmDominates das Fenster trägt den Grund „Atemrhythmus dominiert“
     */
    fun update(
        alpha1: Double?, quality: Alpha1Quality?, maxReductionW: Double, active: Boolean,
        rhythmDominates: Boolean = false,
    ): DfaGuardOutput {
        val cfg = config
        if (sinceStepDown < Int.MAX_VALUE / 2) sinceStepDown++
        if (sinceStepUp < Int.MAX_VALUE / 2) sinceStepUp++

        if (!active) {
            reductionW = 0.0
            lowSeconds = 0
            highSeconds = 0
            return DfaGuardOutput(0.0, LimiterState.OFF)
        }
        reductionW = min(reductionW, max(0.0, maxReductionW))

        val usable = alpha1 != null && alpha1.isFinite() &&
            quality != null && quality != Alpha1Quality.INVALID &&
            !(rhythmDominates && cfg.freezeOnRhythmDominance)
        val state: LimiterState
        if (!usable) {
            lowSeconds = 0
            highSeconds = 0
            state = if (reductionW > 0.0) LimiterState.FROZEN else LimiterState.IDLE
        } else if (alpha1!! < cfg.targetAlpha) {
            lowSeconds++
            highSeconds = 0
            if (reductionW >= maxReductionW - 1e-9) {
                state = LimiterState.AT_FLOOR
            } else {
                if (lowSeconds >= cfg.stableLowS && sinceStepDown >= cfg.stepDownIntervalS) {
                    reductionW = min(maxReductionW, reductionW + cfg.stepDownW)
                    sinceStepDown = 0
                }
                state = if (reductionW > 0.0) LimiterState.REDUCING else LimiterState.IDLE
            }
        } else if (alpha1 > cfg.targetAlpha + cfg.hysteresis && reductionW > 0.0) {
            highSeconds++
            lowSeconds = 0
            if (highSeconds >= cfg.stableHighS && sinceStepUp >= cfg.stepUpIntervalS &&
                sinceStepDown >= cfg.stepUpIntervalS
            ) {
                reductionW = max(0.0, reductionW - cfg.stepUpW)
                sinceStepUp = 0
            }
            state = if (reductionW > 0.0) LimiterState.RECOVERING else LimiterState.IDLE
        } else {
            lowSeconds = 0
            highSeconds = 0
            state = if (reductionW > 0.0) LimiterState.HOLDING else LimiterState.IDLE
        }

        if (reductionW > 0.0) throttledSeconds++
        return DfaGuardOutput(reductionW, state)
    }
}
