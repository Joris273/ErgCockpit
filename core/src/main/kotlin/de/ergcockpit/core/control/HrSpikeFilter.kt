package de.ergcockpit.core.control

import kotlin.math.abs

/**
 * Plausibilitätsfilter für die Herzfrequenz vor dem HR+-Regler.
 *
 * Die Herzfrequenz ändert sich physiologisch nur wenige Schläge pro Sekunde. Ein Wert, der weit
 * vom Median der letzten gültigen Werte abweicht, gilt als Sensor-Ausreißer und wird durch den
 * letzten gültigen Wert ersetzt. Bleibt der neue Pegel über [rebaselineAfter] Sekunden in sich
 * stimmig, wird er als echt übernommen (z. B. nach einem längeren Kontaktverlust).
 *
 * Die Rohwerte selbst bleiben unverändert; der Filter liefert nur den Wert für die Regelung.
 */
class HrSpikeFilter(
    private val maxJumpBpm: Double = 12.0,
    private val historySize: Int = 5,
    private val rebaselineAfter: Int = 8,
    private val holdSeconds: Int = 5,
    private val minBpm: Int = 30,
    private val maxBpm: Int = 230,
) {
    data class Result(
        /** Wert für die Regelung; `null`, wenn kein verlässlicher Wert vorliegt */
        val bpm: Double?,
        /** `true`, wenn der Rohwert dieser Sekunde verworfen wurde */
        val rejected: Boolean,
    )

    private val history = ArrayDeque<Double>()
    private val pending = ArrayList<Double>()
    private var lastAccepted: Double? = null
    private var secondsSinceAccepted = 0

    /** Anzahl der seit Beginn verworfenen Rohwerte */
    var rejectedCount: Int = 0
        private set

    fun reset() {
        history.clear()
        pending.clear()
        lastAccepted = null
        secondsSinceAccepted = 0
        rejectedCount = 0
    }

    /**
     * Verarbeitet den Rohwert einer Sekunde.
     *
     * @param rawBpm Rohwert des Sensors oder `null` bei fehlendem Wert
     * @param rrSuspect `true`, wenn in dieser Sekunde ein R-R-Artefakt erkannt wurde; die
     *   zulässige Abweichung wird dann halbiert
     */
    fun accept(rawBpm: Int?, rrSuspect: Boolean = false): Result {
        if (rawBpm == null) {
            secondsSinceAccepted++
            return Result(held(), rejected = false)
        }
        if (rawBpm < minBpm || rawBpm > maxBpm) return reject(null)

        val value = rawBpm.toDouble()
        if (history.isEmpty()) return take(value)

        val reference = median(history)
        // Nach einer Lücke darf der Wert weiter gewandert sein (bis ca. 3 bpm je fehlender Sekunde; die normale
        // Sekunde deckt maxJumpBpm ab). Früher fehlte eine Sekunde Zulage (Befund N7).
        val gapAllowance = 3.0 * secondsSinceAccepted.coerceIn(0, 10)
        val allowed = (if (rrSuspect) maxJumpBpm / 2.0 else maxJumpBpm) + gapAllowance
        if (abs(value - reference) <= allowed) return take(value)
        return reject(value)
    }

    private fun take(value: Double): Result {
        history.addLast(value)
        while (history.size > historySize) history.removeFirst()
        pending.clear()
        lastAccepted = value
        secondsSinceAccepted = 0
        return Result(value, rejected = false)
    }

    private fun reject(value: Double?): Result {
        rejectedCount++
        secondsSinceAccepted++
        if (value != null) {
            pending.add(value)
            val consistent = pending.size >= rebaselineAfter &&
                (pending.max() - pending.min()) <= maxJumpBpm
            if (consistent) {
                // Der neue Pegel hält an und ist in sich stimmig: als echten Wert übernehmen.
                history.clear()
                pending.takeLast(historySize).forEach { history.addLast(it) }
                pending.clear()
                lastAccepted = value
                secondsSinceAccepted = 0
                return Result(value, rejected = false)
            }
            if (pending.size > rebaselineAfter * 2) pending.removeAt(0)
        } else {
            pending.clear()
        }
        return Result(held(), rejected = true)
    }

    private fun held(): Double? =
        if (secondsSinceAccepted <= holdSeconds.coerceAtLeast(rebaselineAfter)) lastAccepted else null

    private fun median(values: Collection<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else 0.5 * (sorted[mid - 1] + sorted[mid])
    }
}
