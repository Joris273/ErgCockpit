package de.ergcockpit.core.engine

/**
 * Hält den letzten gültigen Wert einer Anzeige höchstens [holdMs] lang.
 *
 * [update] mit `null` (keine gültige Schätzung) liefert weiter den letzten Wert, bis er älter als [holdMs] ist;
 * danach `null` (Anzeige „–“). Ein Zeitsprung zurück (neue Fahrt) verwirft den alten Wert.
 */
class HeldValue(private val holdMs: Long) {
    private var value: Double? = null
    private var atMs = Long.MIN_VALUE

    /**
     * @param measuredAtMs Zeit der Messung, auf der [current] beruht (z. B. letzter Herzschlag); die Haltezeit
     *   läuft ab dort, nicht ab der Berechnung (Befund M6). Standard: [nowMs].
     */
    fun update(current: Double?, nowMs: Long, measuredAtMs: Long = nowMs): Double? {
        if (current != null) {
            value = current
            atMs = minOf(measuredAtMs, nowMs)
            if (nowMs - atMs > holdMs) {
                value = null
                return null
            }
            return current
        }
        val last = value ?: return null
        if (nowMs < atMs || nowMs - atMs > holdMs) {
            value = null
            return null
        }
        return last
    }
}
