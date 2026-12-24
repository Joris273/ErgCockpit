package de.ergcockpit.core.fit

import com.garmin.fit.Activity
import com.garmin.fit.ActivityMesg
import com.garmin.fit.DateTime
import com.garmin.fit.DeveloperDataIdMesg
import com.garmin.fit.DeveloperField
import com.garmin.fit.DeviceInfoMesg
import com.garmin.fit.Event
import com.garmin.fit.EventMesg
import com.garmin.fit.EventType
import com.garmin.fit.FieldDescriptionMesg
import com.garmin.fit.FileEncoder
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.FitBaseType
import com.garmin.fit.HrvMesg
import de.ergcockpit.core.dsp.robust.RobustDfa
import com.garmin.fit.LapMesg
import com.garmin.fit.LapTrigger
import com.garmin.fit.Manufacturer
import com.garmin.fit.MesgNum
import com.garmin.fit.RecordMesg
import com.garmin.fit.SessionMesg
import com.garmin.fit.SessionTrigger
import com.garmin.fit.Sport
import com.garmin.fit.SubSport
import de.ergcockpit.core.dsp.RrBeat
import de.ergcockpit.core.engine.LapMark
import de.ergcockpit.core.engine.RangeStats
import de.ergcockpit.core.engine.RideMarker
import de.ergcockpit.core.engine.RideSample
import de.ergcockpit.core.engine.RideSummary
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Date
import kotlin.math.roundToInt

/**
 * Namen und Kennungen der Developer-Felder in den `record`-Nachrichten.
 *
 * Intervals.icu erkennt DFA a1 am Feldnamen der Connect-IQ-App alphaHRV. Belegt ist `Alpha1`
 * (Aussage des Intervals.icu-Entwicklers im Forum); hier steht der finale robuste Wert
 * ([de.ergcockpit.core.engine.Alpha1Final]), bei Qualität „ungültig“ bleibt das Feld leer.
 * Für die Atemfrequenz gibt es keinen belegten Entwicklerfeld-Namen; sie steht
 * deshalb zusätzlich im nativen FIT-Feld `enhanced_respiration_rate`.
 * `Alpha1Quality` (uint8) trägt die Güte des Fensters: 0 = ungültig, 1 = eingeschränkt, 2 = gut
 * ([de.ergcockpit.core.dsp.robust.Alpha1Quality.code]); es steht in jedem Record, für den ein Fenster existiert.
 * Feldnummer 1 (früher `Artifacts`) bleibt frei.
 *
 * Ereignismarken stehen als `event` mit event = user_marker, event_type = marker und
 * data = [de.ergcockpit.core.engine.MarkerKind.code] in der Datei ([FitMarkerReader] liest sie zurück).
 */
object DevFields {
    const val ALPHA1 = "Alpha1"
    const val ALPHA1_QUALITY = "Alpha1Quality"
    const val RESPIRATION = "RespRate"

    const val ALPHA1_NUM: Short = 0
    const val RESPIRATION_NUM: Short = 2
    const val ALPHA1_QUALITY_NUM: Short = 3

    /**
     * Feste Anwendungskennung von ErgCockpit (16 Byte, zufällig gewählt).
     * Nur Werte unter 0x80: das Java-FIT-SDK schreibt größere Bytes als „ungültig“ (0xFF).
     */
    val APPLICATION_ID: ByteArray = byteArrayOf(
        0x7C, 0x1E, 0x5A, 0x13, 0x4B, 0x20, 0x4D, 0x6F,
        0x21, 0x58, 0x0E, 0x43, 0x1D, 0x42, 0x61, 0x37,
    )
}

/** Alles, was für die FIT-Datei einer Einheit nötig ist. */
data class RideExport(
    val name: String,
    val samples: List<RideSample>,
    /** alle Roh-R-R-Intervalle, auch die als Artefakt markierten */
    val beats: List<RrBeat>,
    val laps: List<LapMark>,
    val ftpW: Int,
    /** `true` = sub_sport virtual_activity statt indoor_cycling */
    val virtualActivity: Boolean = false,
    val appVersion: Int = 100,
    /** Ereignismarken der Fahrt (Seufzer, Atem anhalten, Trinken, Metronom) */
    val markers: List<RideMarker> = emptyList(),
)

/**
 * Schreibt eine Einheit als FIT-Aktivitätsdatei (Protokoll 2.0, wegen der Developer-Felder).
 *
 * Aufbau: file_id, device_info, developer_data_id, field_description ×3, Timer-Start, `record` bei t = 0,
 * dann `record` je Sekunde mit eingestreuten `hrv`-Nachrichten und Marken-`event`s, `lap` je Runde,
 * Timer-Stopp, `session`, `activity`. Es werden keine Positionsfelder geschrieben.
 * Alle Zeitstempel liegen auf der [FitTimeline] (ganze Sekunden): 60 min ohne Pause = 3601 Records,
 * letzter − erster = 3600 s = `total_elapsed_time` = `total_timer_time`.
 */
object FitExporter {

    private const val HRV_VALUES_PER_MESSAGE = 5

    /**
     * Schreibt die Datei atomar (Befund M12): erst in eine Nachbardatei `….tmp`, dann auf die Platte gezwungen und
     * umbenannt. Fällt der Strom mitten im Schreiben aus, bleibt am Zielort entweder nichts oder die alte Datei,
     * nie eine leere oder halbe.
     */
    fun write(file: File, ride: RideExport) {
        require(ride.samples.isNotEmpty()) { "Einheit ohne Samples" }
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            encode(tmp, ride)
            FileOutputStream(tmp, true).use { it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            tmp.delete()
        }
    }

    private fun encode(file: File, ride: RideExport) {
        val samples = ride.samples
        val session = RideSummary.of(samples, ftpW = ride.ftpW)!!
        val time = FitTimeline(samples)
        val encoder = FileEncoder(file, Fit.ProtocolVersion.V2_0)
        try {
            encoder.write(fileId(time.startMs))
            encoder.write(deviceInfo(time.startMs, ride.appVersion))

            val developerId = DeveloperDataIdMesg().apply {
                DevFields.APPLICATION_ID.forEachIndexed { i, b -> setApplicationId(i, b) }
                developerDataIndex = 0
                applicationVersion = ride.appVersion.toLong()
            }
            encoder.write(developerId)
            val alphaDesc = fieldDescription(DevFields.ALPHA1_NUM, DevFields.ALPHA1, "")
            val respirationDesc = fieldDescription(DevFields.RESPIRATION_NUM, DevFields.RESPIRATION, "brpm")
            val qualityDesc = fieldDescription(DevFields.ALPHA1_QUALITY_NUM, DevFields.ALPHA1_QUALITY, "", FitBaseType.UINT8)
            encoder.write(alphaDesc)
            encoder.write(respirationDesc)
            encoder.write(qualityDesc)

            encoder.write(timerEvent(time.startMs, EventType.START))

            val markers = ride.markers.sortedBy { it.timeMs }
            var markerIndex = 0
            fun flushMarkers(untilMs: Long) {
                while (markerIndex < markers.size && markers[markerIndex].timeMs <= untilMs) {
                    val marker = markers[markerIndex++]
                    encoder.write(markerEvent(time.at(marker.timeMs), marker))
                }
            }

            // Record bei t = 0 (= start_time): sonst beginnt die Aufzeichnung erst nach der ersten Sekunde, und
            // Strava rechnet die Dauer aus erstem bis letztem Record (60 min wurden 59:59).
            val first = samples.first()
            encoder.write(
                RecordMesg().apply {
                    timestamp = fitTime(time.startMs)
                    first.powerW?.let { power = it.coerceIn(0, 65534) }
                    first.heartRate?.let { heartRate = it.coerceIn(0, 254).toShort() }
                    first.cadence?.let { cadence = it.coerceIn(0, 254).toShort() }
                    enhancedSpeed = first.speedMs.toFloat()
                    distance = 0f
                },
            )

            val beats = ride.beats.sortedBy { it.timeMs }
            var beatIndex = 0
            val pending = ArrayList<Float>(HRV_VALUES_PER_MESSAGE)
            fun flushHrv() {
                if (pending.isEmpty()) return
                val mesg = HrvMesg()
                pending.forEachIndexed { i, v -> mesg.setTime(i, v) }
                encoder.write(mesg)
                pending.clear()
            }

            val lapStats = RideSummary.laps(samples, ride.laps.ifEmpty { listOf(LapMark(0, 0, ride.name, false)) }, ride.ftpW)
            val lapEnds = HashMap<Int, Pair<Int, RangeStats>>()
            lapStats.forEachIndexed { i, (mark, stats) ->
                val end = lapStats.getOrNull(i + 1)?.first?.startSampleIndex ?: samples.size
                lapEnds[end - 1] = i to stats
                check(mark.startSampleIndex < end)
            }

            var deferredLap: (() -> Unit)? = null
            for ((i, sample) in samples.withIndex()) {
                if (time.pauseBefore(i)) {
                    // Pause: Timer anhalten und zum nächsten Sample wieder starten.
                    encoder.write(timerEvent(time.sample(i - 1), EventType.STOP_ALL))
                    flushMarkers(sample.timeMs - 1000) // Marken aus der Pause zwischen Stopp und Start
                    encoder.write(timerEvent(time.sample(i) - 1000, EventType.START))
                }
                // Runde, die bis zum Ende einer Pause auf ihrer Grenze reicht: erst jetzt, damit die Zeitstempel
                // in Dateireihenfolge nicht zurückspringen
                deferredLap?.invoke()
                deferredLap = null
                // Marken in Zeitreihenfolge vor dem Record, zu dessen Sekunde sie gehören
                flushMarkers(sample.timeMs)
                val record = RecordMesg().apply {
                    timestamp = fitTime(time.sample(i))
                    sample.powerW?.let { power = it.coerceIn(0, 65534) }
                    sample.heartRate?.let { heartRate = it.coerceIn(0, 254).toShort() }
                    sample.cadence?.let { cadence = it.coerceIn(0, 254).toShort() }
                    enhancedSpeed = sample.speedMs.toFloat()
                    distance = sample.distanceM.toFloat()
                    sample.respiration?.let { enhancedRespirationRate = it.toFloat() }
                }
                sample.alpha1?.let { record.addDeveloperField(developerValue(alphaDesc, developerId, it)) }
                sample.respiration?.let { record.addDeveloperField(developerValue(respirationDesc, developerId, it)) }
                sample.alpha1Quality?.let {
                    record.addDeveloperField(DeveloperField(qualityDesc, developerId).apply { setValue(it.code.toShort()) })
                }
                encoder.write(record)

                // R-R-Intervalle bis zu diesem Zeitpunkt, in Sekunden auf ganze ms, höchstens fünf je Nachricht.
                // Dieselbe Folge wertet Alpha1Final aus (Reihenfolge, Filter und Rundung gleich).
                while (beatIndex < beats.size && beats[beatIndex].timeMs <= sample.timeMs) {
                    val rr = beats[beatIndex++].rrMs
                    if (RobustDfa.isUsable(rr)) {
                        pending.add((RobustDfa.quantize(rr) / 1000.0).toFloat())
                        if (pending.size == HRV_VALUES_PER_MESSAGE) flushHrv()
                    }
                }
                flushHrv()

                lapEnds[i]?.let { (lapIndex, stats) ->
                    val mark = lapStats[lapIndex].first
                    val last = i == samples.lastIndex
                    // Befund M4: Eine Pause auf der Rundengrenze zählt zur Runde davor; die Runden schließen lückenlos
                    // aneinander an (Summe der Rundenzeiten = Sitzungszeit). Die Timer-Zeit bleibt die gefahrene Zeit.
                    val endMs = if (last) time.sample(i) else time.sample(i + 1) - 1000
                    val span = time.sample(mark.startSampleIndex) - 1000..endMs
                    val write = { encoder.write(lap(lapIndex, stats, span, mark.manual, last)) }
                    if (!last && time.pauseBefore(i + 1)) deferredLap = write else write()
                }
            }

            flushMarkers(Long.MAX_VALUE)
            val endMs = time.endMs
            encoder.write(timerEvent(endMs, EventType.STOP_ALL))
            encoder.write(session(session, time.startMs..endMs, ride, lapStats.size))
            encoder.write(
                ActivityMesg().apply {
                    timestamp = fitTime(endMs)
                    totalTimerTime = session.timerS.toFloat()
                    numSessions = 1
                    type = Activity.MANUAL
                    event = Event.ACTIVITY
                    eventType = EventType.STOP
                },
            )
        } finally {
            encoder.close()
        }
    }

    private fun fitTime(epochMs: Long) = DateTime(Date(epochMs))

    private fun fileId(startMs: Long) = FileIdMesg().apply {
        type = com.garmin.fit.File.ACTIVITY
        manufacturer = Manufacturer.DEVELOPMENT
        product = 1
        serialNumber = 1L
        timeCreated = fitTime(startMs)
    }

    private fun deviceInfo(startMs: Long, appVersion: Int) = DeviceInfoMesg().apply {
        timestamp = fitTime(startMs)
        deviceIndex = 0
        manufacturer = Manufacturer.DEVELOPMENT
        product = 1
        productName = "ErgCockpit"
        softwareVersion = appVersion / 100f
    }

    private fun fieldDescription(number: Short, name: String, units: String, baseType: Short = FitBaseType.FLOAT32) =
        FieldDescriptionMesg().apply {
        developerDataIndex = 0
        fieldDefinitionNumber = number
        fitBaseTypeId = baseType
        setFieldName(0, name)
        setUnits(0, units)
        nativeMesgNum = MesgNum.RECORD
    }

    private fun developerValue(description: FieldDescriptionMesg, id: DeveloperDataIdMesg, value: Double): DeveloperField =
        DeveloperField(description, id).apply { setValue(value.toFloat()) }

    private fun timerEvent(timeMs: Long, type: EventType) = EventMesg().apply {
        timestamp = fitTime(timeMs)
        event = Event.TIMER
        eventType = type
    }

    private fun markerEvent(fitMs: Long, marker: RideMarker) = EventMesg().apply {
        timestamp = fitTime(fitMs)
        event = Event.USER_MARKER
        eventType = EventType.MARKER
        data = marker.kind.code.toLong()
    }

    /** @param span Beginn und Ende auf der [FitTimeline] (ganze Sekunden) */
    private fun lap(index: Int, s: RangeStats, span: LongRange, manual: Boolean, last: Boolean) = LapMesg().apply {
        messageIndex = index
        timestamp = fitTime(span.last)
        startTime = fitTime(span.first)
        totalElapsedTime = ((span.last - span.first) / 1000).toFloat()
        totalTimerTime = s.timerS.toFloat()
        totalDistance = s.distanceM.toFloat()
        enhancedAvgSpeed = s.avgSpeedMs.toFloat()
        enhancedMaxSpeed = s.maxSpeedMs.toFloat()
        s.avgPowerW?.let { avgPower = it.roundToInt() }
        s.maxPowerW?.let { maxPower = it }
        s.normalizedPowerW?.let { normalizedPower = it.roundToInt() }
        s.avgHeartRate?.let { avgHeartRate = it.roundToInt().toShort() }
        s.maxHeartRate?.let { maxHeartRate = it.toShort() }
        s.avgCadence?.let { avgCadence = it.roundToInt().toShort() }
        s.maxCadence?.let { maxCadence = it.coerceIn(0, 254).toShort() }
        totalWork = (s.workKj * 1000.0).toLong()
        event = Event.LAP
        eventType = EventType.STOP
        lapTrigger = when {
            manual -> LapTrigger.MANUAL
            last -> LapTrigger.SESSION_END
            else -> LapTrigger.TIME
        }
        sport = Sport.CYCLING
    }

    private fun session(s: RangeStats, span: LongRange, ride: RideExport, lapCount: Int) = SessionMesg().apply {
        messageIndex = 0
        timestamp = fitTime(span.last)
        startTime = fitTime(span.first)
        totalElapsedTime = ((span.last - span.first) / 1000).toFloat()
        totalTimerTime = s.timerS.toFloat()
        totalDistance = s.distanceM.toFloat()
        enhancedAvgSpeed = s.avgSpeedMs.toFloat()
        enhancedMaxSpeed = s.maxSpeedMs.toFloat()
        s.avgPowerW?.let { avgPower = it.roundToInt() }
        s.maxPowerW?.let { maxPower = it }
        s.normalizedPowerW?.let { np ->
            normalizedPower = np.roundToInt()
            if (ride.ftpW > 0) intensityFactor = (np / ride.ftpW).toFloat()
            s.tss?.let { trainingStressScore = it.toFloat() }
        }
        if (ride.ftpW > 0) thresholdPower = ride.ftpW
        s.avgHeartRate?.let { avgHeartRate = it.roundToInt().toShort() }
        s.maxHeartRate?.let { maxHeartRate = it.toShort() }
        s.avgCadence?.let { avgCadence = it.roundToInt().toShort() }
        s.maxCadence?.let { maxCadence = it.coerceIn(0, 254).toShort() }
        totalWork = (s.workKj * 1000.0).toLong()
        sport = Sport.CYCLING
        subSport = if (ride.virtualActivity) SubSport.VIRTUAL_ACTIVITY else SubSport.INDOOR_CYCLING
        firstLapIndex = 0
        numLaps = lapCount
        event = Event.SESSION
        eventType = EventType.STOP
        trigger = SessionTrigger.ACTIVITY_END
    }
}
