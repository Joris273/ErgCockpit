package de.ergcockpit.core.fit

import de.ergcockpit.core.engine.RideSample
import kotlin.math.roundToLong

/**
 * Zeitachse einer FIT-Datei in ganzen Sekunden (Epoch-ms, immer Vielfache von 1000).
 *
 * FIT-Zeitstempel haben Sekundenauflösung, die Tick-Zeiten der Engine zittern um einige Millisekunden. Direkt
 * abgeschnitten ergaben sie doppelte oder fehlende Sekunden und Dauern wie 3659,999 s statt 3660 s. Hier gilt:
 * - [startMs]: Beginn der ersten Sekunde (erstes Sample − 1 s), auf die ganze Sekunde abgerundet; dort stehen
 *   `start_time`, der Timer-Start und der Record bei t = 0.
 * - Jedes Sample ist eine Sekunde Fahrzeit und steht eine Sekunde nach dem vorigen ([sample]), außer nach einer
 *   Pause: Dann liegt es so viele ganze Sekunden später, wie die Wanduhr gegenüber der Sample-Zählung
 *   **dauerhaft** vorausläuft.
 *
 * „Dauerhaft“ heißt: der Versatz (gerundete Wanduhr − Sample-Nummer) ist bei keinem späteren Sample kleiner.
 * Ein einzelner verspäteter Takt, den die Taktschleife gleich wieder aufholt, erzeugt so keine Scheinpause mehr
 * (früher genügte eine Lücke über 1,5 s, Befund M2); eine gedrückte Pause oder ein Standby verschiebt dagegen
 * alle folgenden Samples und bleibt erhalten. Läuft die Wanduhr zurück, gibt es keine negative Pause.
 *
 * Damit gilt ohne Pause: letzter − erster Record = Zahl der Samples = Fahrzeit = Gesamtzeit.
 */
class FitTimeline(private val samples: List<RideSample>) {

    val startMs: Long
    private val sampleMs = LongArray(samples.size)

    init {
        require(samples.isNotEmpty())
        val rawStart = samples.first().timeMs - 1000
        startMs = Math.floorDiv(rawStart, 1000L) * 1000L
        val n = samples.size
        // Versatz je Sample in ganzen Sekunden, dann von hinten das Minimum: nur bleibender Versatz zählt
        val offset = LongArray(n) { i -> ((samples[i].timeMs - rawStart) / 1000.0).roundToLong() - (i + 1) }
        for (i in n - 2 downTo 0) offset[i] = minOf(offset[i], offset[i + 1])
        val base = offset[0]
        for (i in 0 until n) sampleMs[i] = startMs + (i + 1 + offset[i] - base) * 1000
    }

    /** Zeitstempel des Records zu Sample [index] (Ende seiner Sekunde) */
    fun sample(index: Int): Long = sampleMs[index]

    /** `true`, wenn vor Sample [index] eine Pause liegt (mehr als eine Sekunde Abstand auf der Achse) */
    fun pauseBefore(index: Int): Boolean = index > 0 && sampleMs[index] - sampleMs[index - 1] > 1000

    /** Ende der Datei = letztes Sample */
    val endMs: Long get() = sampleMs.last()

    /**
     * Ein beliebiger Zeitpunkt der Fahrt (Wanduhr, ms) auf der Achse: relativ zum nächsten Sample danach,
     * auf ganze Sekunden gerundet und zwischen dieses Sample und das davor geklemmt, damit die Reihenfolge
     * zu Records und Timer-Ereignissen stimmt. Nach dem letzten Sample: dessen Zeit.
     */
    fun at(wallMs: Long): Long {
        var lo = 0
        var hi = samples.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (samples[mid].timeMs < wallMs) lo = mid + 1 else hi = mid
        }
        if (lo == samples.size) return endMs
        val offset = Math.round((samples[lo].timeMs - wallMs) / 1000.0) * 1000
        val lower = if (lo > 0) sampleMs[lo - 1] else startMs
        return (sampleMs[lo] - offset).coerceIn(lower, sampleMs[lo])
    }
}
