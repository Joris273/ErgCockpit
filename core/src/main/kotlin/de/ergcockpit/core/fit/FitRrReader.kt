package de.ergcockpit.core.fit

import com.garmin.fit.Decode
import com.garmin.fit.HrvMesgListener
import com.garmin.fit.MesgBroadcaster
import java.io.File
import java.io.FileInputStream

/** Liest die R-R-Intervalle aus den `hrv`-Nachrichten einer FIT-Datei. */
object FitRrReader {

    /**
     * @return Intervalle in ms in Dateireihenfolge, auf ganze ms gerundet (die Datei speichert Sekunden mit
     *   Skalierung 1000; die Rundung entfernt das Float-Rauschen der Rückrechnung)
     */
    fun read(file: File): DoubleArray {
        val out = ArrayList<Double>()
        FileInputStream(file).use { input ->
            val broadcaster = MesgBroadcaster(Decode())
            broadcaster.addListener(HrvMesgListener { m ->
                for (i in 0 until m.numTime) {
                    val v = m.getTime(i) ?: continue
                    out += Math.round(v.toDouble() * 1000.0).toDouble()
                }
            })
            broadcaster.run(input)
        }
        return out.toDoubleArray()
    }
}
