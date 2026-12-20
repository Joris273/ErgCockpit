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
 * - Jedes Sample steht genau eine Sekunde nach dem vorigen ([sample]); ein Sample ist eine Sekunde Fahrzeit.
 * - Nach einer Pause (Lücke > `pauseGapMs`) setzt die Achse an der auf ganze Sekunden gerundeten Wanduhrzeit
 *   wieder auf, mindestens eine Sekunde nach dem letzten Sample vor der Pause.
 *
 * Damit gilt ohne Pause: letzter − erster Record = Zahl der Samples = Fahrzeit = Gesamtzeit.
 */
class FitTimeline(private val samples: List<RideSample>, pauseGapMs: Long) {

    val startMs: Long
    private val sampleMs = LongArray(samples.size)

    init {
        require(samples.isNotEmpty())
        val rawStart = samples.first().timeMs - 1000
        startMs = Math.floorDiv(rawStart, 1000L) * 1000L
        for (i in samples.indices) {
            sampleMs[i] = when {
                i == 0 -> startMs + 1000
                samples[i].timeMs - samples[i - 1].timeMs > pauseGapMs -> {
                    val wall = startMs + ((samples[i].timeMs - rawStart) / 1000.0).roundToLong() * 1000
                    maxOf(sampleMs[i - 1] + 1000, wall)
                }
                else -> sampleMs[i - 1] + 1000
            }
        }
    }

    /** Zeitstempel des Records zu Sample [index] (Ende seiner Sekunde) */
    fun sample(index: Int): Long = sampleMs[index]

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
