package de.ergcockpit.core.engine

/**
 * Art einer Ereignismarke, die der Fahrer während der Fahrt setzt (Knopf oder Taste). Die Marken erklären
 * Auffälligkeiten im α1-Verlauf: ein Seufzer oder angehaltener Atem verschiebt die Atemfrequenz, ein Metronom
 * gibt sie vor.
 *
 * @param code feste Kennung für Datenbank und FIT-Datei; nie umnummerieren
 * @param key Taste auf einer angeschlossenen Tastatur (Metronom wechselt zwischen an und aus)
 */
enum class MarkerKind(val code: Int, val label: String, val key: Int) {
    SIGH(1, "Seufzer", 1),
    BREATH_HOLD(2, "Atem anhalten", 2),
    DRINK(3, "Trinken", 3),
    METRONOME_ON(4, "Metronom an", 4),
    METRONOME_OFF(5, "Metronom aus", 4),
    ;

    companion object {
        fun ofCode(code: Int): MarkerKind? = entries.firstOrNull { it.code == code }
    }
}

/** Eine gesetzte Marke mit Epochenzeit in ms. */
data class RideMarker(val timeMs: Long, val kind: MarkerKind)
