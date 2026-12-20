package de.ergcockpit.core.fit

import com.garmin.fit.Decode
import com.garmin.fit.Event
import com.garmin.fit.EventMesgListener
import com.garmin.fit.EventType
import com.garmin.fit.MesgBroadcaster
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideMarker
import java.io.File
import java.io.FileInputStream

/**
 * Liest die Ereignismarken aus einer FIT-Datei: `event` mit event = user_marker, event_type = marker,
 * data = [MarkerKind.code]. Unbekannte Codes und fremde Ereignisse werden übergangen.
 * Die Zeit hat die Auflösung der FIT-Zeitstempel (ganze Sekunden).
 */
object FitMarkerReader {

    fun read(file: File): List<RideMarker> {
        val out = ArrayList<RideMarker>()
        FileInputStream(file).use { input ->
            val broadcaster = MesgBroadcaster(Decode())
            broadcaster.addListener(EventMesgListener { m ->
                if (m.event != Event.USER_MARKER || m.eventType != EventType.MARKER) return@EventMesgListener
                val kind = m.data?.let { MarkerKind.ofCode(it.toInt()) } ?: return@EventMesgListener
                val time = m.timestamp ?: return@EventMesgListener
                out += RideMarker(time.date.time, kind)
            })
            broadcaster.run(input)
        }
        return out
    }
}
