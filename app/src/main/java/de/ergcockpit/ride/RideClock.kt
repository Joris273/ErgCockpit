package de.ergcockpit.ride

import android.os.SystemClock

/**
 * Zeitquelle für Aufzeichnung und Sensorpakete (Befund M3): Wanduhrzeit, die zwischen zwei Verankerungen
 * mit der monotonen Systemlaufzeit fortschreitet. Stellt das System die Uhr während einer Fahrt um
 * (Netzzeit, Zeitzone), springen Sample- und Schlagzeiten nicht mit; die FIT-Datei bekommt weder eine
 * Scheinpause noch rückwärts laufende Zeiten. Neu an die Wanduhr gebunden wird nur vor einer Fahrt
 * ([reanchor]), wenn keine Aufzeichnung läuft.
 */
object RideClock {
    private class Anchor(val wallMs: Long, val monoMs: Long)

    @Volatile
    private var anchor = Anchor(System.currentTimeMillis(), SystemClock.elapsedRealtime())

    fun now(): Long {
        val a = anchor
        return a.wallMs + (SystemClock.elapsedRealtime() - a.monoMs)
    }

    /** Bindet die Uhr neu an die Wanduhr. Nur aufrufen, solange nichts aufgezeichnet wird. */
    fun reanchor() {
        anchor = Anchor(System.currentTimeMillis(), SystemClock.elapsedRealtime())
    }
}
