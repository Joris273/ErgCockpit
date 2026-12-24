package de.ergcockpit.core.control

/**
 * ERG-Sanftanlauf: Nach dem Start und nach einer Pause wird die Sollleistung über einige Sekunden
 * eingeblendet, damit der Trainer aus dem Stand nicht schlagartig den vollen Widerstand aufbaut.
 * Intervallwechsel und Sprünge im Workout blenden nicht ein: dort gilt das volle Soll sofort.
 */
class SoftStart(
    private val rampSeconds: Int = 5,
    private val startFraction: Double = 0.5,
) {
    private var elapsed = Int.MAX_VALUE / 2

    /** `true`, solange die Einblendung läuft */
    val active: Boolean get() = elapsed < rampSeconds

    /** Startet die Einblendung neu. */
    fun trigger() {
        elapsed = 0
    }

    /** Beendet die Einblendung: Ein Abschnitt ohne ERG-Soll hat nichts einzublenden, der nächste mit Soll gilt sofort. */
    fun cancel() {
        elapsed = rampSeconds
    }

    /** Liefert die Sollleistung dieser Sekunde und zählt die Einblendung weiter. */
    fun apply(targetW: Double): Double {
        if (elapsed >= rampSeconds || rampSeconds <= 0) return targetW
        val fraction = startFraction + (1.0 - startFraction) * (elapsed.toDouble() / rampSeconds)
        elapsed++
        return targetW * fraction.coerceIn(0.0, 1.0)
    }
}
