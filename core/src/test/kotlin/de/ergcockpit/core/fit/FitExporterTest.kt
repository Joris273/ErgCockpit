package de.ergcockpit.core.fit

import com.garmin.fit.Decode
import com.garmin.fit.DeveloperDataIdMesg
import com.garmin.fit.DeveloperDataIdMesgListener
import com.garmin.fit.Event
import com.garmin.fit.EventMesg
import com.garmin.fit.EventMesgListener
import com.garmin.fit.EventType
import com.garmin.fit.FieldDescriptionMesg
import com.garmin.fit.FieldDescriptionMesgListener
import com.garmin.fit.FileIdMesg
import com.garmin.fit.FileIdMesgListener
import com.garmin.fit.FitBaseType
import com.garmin.fit.HrvMesg
import com.garmin.fit.HrvMesgListener
import com.garmin.fit.LapMesg
import com.garmin.fit.LapMesgListener
import com.garmin.fit.LapTrigger
import com.garmin.fit.MesgBroadcaster
import com.garmin.fit.RecordMesg
import com.garmin.fit.RecordMesgListener
import com.garmin.fit.SessionMesg
import com.garmin.fit.SessionMesgListener
import com.garmin.fit.Sport
import com.garmin.fit.SubSport
import de.ergcockpit.core.dsp.ArtifactType
import de.ergcockpit.core.dsp.RrBeat
import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.dsp.robust.RobustDfa
import de.ergcockpit.core.engine.Alpha1Final
import de.ergcockpit.core.engine.LapMark
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideMarker
import de.ergcockpit.core.engine.RideSample
import de.ergcockpit.core.engine.RideSummary
import de.ergcockpit.core.physics.SpeedModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream

/** Alles, was der Decoder aus einer Datei liest. */
class DecodedFit(file: File) {
    val fileIds = ArrayList<FileIdMesg>()
    val records = ArrayList<RecordMesg>()
    val hrv = ArrayList<HrvMesg>()
    val laps = ArrayList<LapMesg>()
    val sessions = ArrayList<SessionMesg>()
    val developerIds = ArrayList<DeveloperDataIdMesg>()
    val fieldDescriptions = ArrayList<FieldDescriptionMesg>()
    val events = ArrayList<EventMesg>()
    val integrityOk: Boolean

    init {
        integrityOk = FileInputStream(file).use { Decode().checkFileIntegrity(it) }
        val decode = Decode()
        val broadcaster = MesgBroadcaster(decode)
        broadcaster.addListener(FileIdMesgListener { fileIds.add(it) })
        broadcaster.addListener(RecordMesgListener { records.add(it) })
        broadcaster.addListener(HrvMesgListener { hrv.add(it) })
        broadcaster.addListener(LapMesgListener { laps.add(it) })
        broadcaster.addListener(SessionMesgListener { sessions.add(it) })
        broadcaster.addListener(DeveloperDataIdMesgListener { developerIds.add(it) })
        broadcaster.addListener(FieldDescriptionMesgListener { fieldDescriptions.add(it) })
        broadcaster.addListener(EventMesgListener { events.add(it) })
        FileInputStream(file).use { decode.read(it, broadcaster) }
    }

    /** Wert eines Developer-Felds in einem Record oder `null`. */
    fun developerValue(record: RecordMesg, name: String): Float? =
        record.developerFields.firstOrNull { it.name == name }?.floatValue

    fun quality(record: RecordMesg): Int? =
        record.developerFields.firstOrNull { it.name == DevFields.ALPHA1_QUALITY }?.shortValue?.toInt()
}

/** Unabhängige Prüfung von Kopf und Prüfsumme nach der FIT-Spezifikation (ohne das SDK). */
object FitStructure {
    private val CRC_TABLE = intArrayOf(
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
    )

    fun crc(bytes: ByteArray, from: Int, to: Int): Int {
        var crc = 0
        for (i in from until to) {
            val b = bytes[i].toInt() and 0xFF
            var tmp = CRC_TABLE[crc and 0xF]
            crc = (crc shr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[b and 0xF]
            tmp = CRC_TABLE[crc and 0xF]
            crc = (crc shr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[(b shr 4) and 0xF]
        }
        return crc
    }

    fun u16(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
    fun u32(bytes: ByteArray, at: Int) = u16(bytes, at).toLong() or (u16(bytes, at + 2).toLong() shl 16)
}

class FitExporterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val startMs = 1_797_000_000_000L // Dezember 2026

    /** 20 min Fahrt mit einer Pause von 60 s nach 10 min, drei Runden, R-R-Reihe mit einem Artefakt. */
    private fun ride(): RideExport {
        val model = SpeedModel()
        val samples = ArrayList<RideSample>()
        val beats = ArrayList<RrBeat>()
        var beatTime = startMs.toDouble()
        var wall = startMs
        for (s in 1..1200) {
            if (s == 601) wall += 60_000 // Pause
            wall += 1000
            val power = if (s <= 600) 150 else 220
            model.step(power.toDouble())
            val hr = 120 + s / 40
            val rr = 60_000.0 / hr
            while (beatTime + rr <= wall) {
                beatTime += rr
                if (beatTime < wall - 1000) beatTime = (wall - 1000).toDouble() + rr // nach der Pause neu aufsetzen
                val artifact = beats.size == 500
                beats += RrBeat(beatTime.toLong(), if (artifact) rr * 2 else rr, if (artifact) ArtifactType.TOO_LONG else ArtifactType.NONE)
            }
            samples += RideSample(
                timeMs = wall, elapsedS = s, powerW = power, heartRate = hr, cadence = if (s % 100 == 0) 0 else 90,
                speedMs = model.speed, distanceM = model.distance, targetW = power, baseTargetW = power,
                // 300..309: Fenster ungültig → Alpha1 leer, Qualität 0
                alpha1 = if (s >= 120 && s !in 300..309) 1.0 - s / 3000.0 else null,
                alpha1Quality = when {
                    s < 120 -> null
                    s in 300..309 -> Alpha1Quality.INVALID
                    s < 600 -> Alpha1Quality.LIMITED
                    else -> Alpha1Quality.GOOD
                },
                respiration = if (s >= 180) 22.5 else null,
                stepIndex = if (s <= 600) 0 else 1,
                lapIndex = when { s <= 600 -> 0; s <= 900 -> 1; else -> 2 },
            )
        }
        val laps = listOf(
            LapMark(0, 0, "Grundlage", manual = false, stepIndex = 0),
            LapMark(1, 600, "Tempo", manual = false, stepIndex = 1),
            LapMark(2, 900, "Runde", manual = true, stepIndex = 1),
        )
        return RideExport("Testfahrt", samples, beats, laps, ftpW = 250, markers = markers)
    }

    /** Marken in zufälliger Reihenfolge, eine mitten in der Pause, eine auf dem letzten Sample. */
    private val markers = listOf(
        RideMarker(startMs + 400_000, MarkerKind.METRONOME_ON),
        RideMarker(startMs + 30_500, MarkerKind.SIGH),
        RideMarker(startMs + 630_000, MarkerKind.DRINK),
        RideMarker(startMs + 700_000, MarkerKind.METRONOME_OFF),
        RideMarker(startMs + 1_260_000, MarkerKind.BREATH_HOLD),
    )

    @Test
    fun `Marken kommen als FIT-Ereignisse zurueck`() {
        val file = temp.newFile("marken.fit")
        FitExporter.write(file, ride())
        // FIT-Zeitstempel haben ganze Sekunden
        val expected = markers.sortedBy { it.timeMs }.map { it.copy(timeMs = it.timeMs / 1000 * 1000) }
        assertEquals(expected, FitMarkerReader.read(file))

        val fit = DecodedFit(file)
        assertTrue(fit.integrityOk)
        val markerEvents = fit.events.filter { it.event == Event.USER_MARKER }
        assertEquals(5, markerEvents.size)
        assertTrue(markerEvents.all { it.eventType == EventType.MARKER })
        assertEquals(expected.map { it.kind.code.toLong() }, markerEvents.map { it.data })
        // alle Ereignisse in Zeitreihenfolge, die Marken liegen zwischen Timer-Start und Timer-Stopp
        val eventTimes = fit.events.map { it.timestamp.timestamp }
        assertTrue(eventTimes.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(Event.TIMER, fit.events.first().event)
        assertEquals(Event.TIMER, fit.events.last().event)
    }

    @Test
    fun `R-R-Werte kommen auf die Millisekunde genau zurueck`() {
        // jede ganze Millisekunde von 250 bis 1999 und dazu Bruchteile um die Rundungsgrenze
        val values = (250..1999).flatMap { listOf(it.toDouble(), it + 0.49, it + 0.51) }
        val beats = ArrayList<RrBeat>()
        var t = startMs.toDouble()
        for (v in values) { t += v; beats += RrBeat(t.toLong(), v, ArtifactType.NONE) }
        val seconds = ((t - startMs) / 1000).toInt() + 1
        val samples = (1..seconds).map { RideSample(startMs + it * 1000L, it, 100, 100, 90, 8.0, it * 8.0) }
        val file = temp.newFile("rr.fit")
        FitExporter.write(file, RideExport("RR", samples, beats, emptyList(), ftpW = 250))
        assertEquals(values.map { Math.round(it).toDouble() }, FitRrReader.read(file).toList())
    }

    @Test
    fun `Roundtrip - Records, HRV, Developer-Felder, Runden und Session`() {
        val ride = ride()
        val file = temp.newFile("test.fit")
        FitExporter.write(file, ride)
        val fit = DecodedFit(file)

        assertTrue("Integritätsprüfung des SDK", fit.integrityOk)
        assertEquals(com.garmin.fit.File.ACTIVITY, fit.fileIds.single().type)

        // record: 1 Hz, vollständige Felder, keine Position
        assertEquals(1200, fit.records.size)
        val first = fit.records.first()
        assertEquals(startMs + 1000, first.timestamp.date.time)
        assertEquals(150, first.power)
        assertEquals(120.toShort(), first.heartRate)
        assertEquals(90.toShort(), first.cadence)
        assertEquals(ride.samples.first().speedMs, first.enhancedSpeed.toDouble(), 0.001)
        assertTrue(fit.records.all { it.positionLat == null && it.positionLong == null })
        assertTrue(fit.records.all { it.enhancedAltitude == null && it.altitude == null })

        // distance: monoton steigend und am Ende gleich dem Modell
        val distances = fit.records.map { it.distance.toDouble() }
        assertTrue(distances.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(distances.zipWithNext().count { (a, b) -> b > a } > 1190)
        assertEquals(ride.samples.last().distanceM, distances.last(), 0.02)

        // Zeitstempel: streng monoton, genau eine Lücke durch die Pause
        val times = fit.records.map { it.timestamp.timestamp }
        assertTrue(times.zipWithNext().all { (a, b) -> b > a })
        assertEquals(1, times.zipWithNext().count { (a, b) -> b - a > 1 })

        // developer_data_id und field_description
        val devId = fit.developerIds.single()
        assertEquals(0.toShort(), devId.developerDataIndex)
        assertEquals(16, devId.numApplicationId)
        assertEquals(DevFields.APPLICATION_ID.toList(), devId.applicationId.map { it.toByte() })
        assertEquals(listOf("Alpha1", "RespRate", "Alpha1Quality"), fit.fieldDescriptions.map { it.getFieldName(0) })
        val alphaDesc = fit.fieldDescriptions.first { it.getFieldName(0) == "Alpha1" }
        assertEquals(FitBaseType.FLOAT32, alphaDesc.fitBaseTypeId)
        assertEquals(0.toShort(), alphaDesc.developerDataIndex)
        assertEquals(DevFields.ALPHA1_NUM, alphaDesc.fieldDefinitionNumber)
        val qualityDesc = fit.fieldDescriptions.first { it.getFieldName(0) == "Alpha1Quality" }
        assertEquals(FitBaseType.UINT8, qualityDesc.fitBaseTypeId)
        assertEquals(DevFields.ALPHA1_QUALITY_NUM, qualityDesc.fieldDefinitionNumber)
        assertNull(fit.fieldDescriptions.firstOrNull { it.getFieldName(0) == "Artifacts" })

        // Developer-Felder in den Records
        assertNull(fit.developerValue(fit.records[50], "Alpha1"))
        assertNull(fit.quality(fit.records[50]))
        val late = fit.records[999]
        assertEquals(1.0 - 1000 / 3000.0, fit.developerValue(late, "Alpha1")!!.toDouble(), 1e-5)
        assertEquals(2, fit.quality(late))
        assertEquals(1, fit.quality(fit.records[199]))
        assertEquals(22.5, fit.developerValue(late, "RespRate")!!.toDouble(), 1e-5)
        assertEquals(22.5, late.enhancedRespirationRate.toDouble(), 0.01)
        // ungültige Fenster: Qualität 0, Alpha1 leer
        val invalid = fit.records.subList(299, 309)
        assertTrue(invalid.all { fit.quality(it) == 0 && fit.developerValue(it, "Alpha1") == null })
        assertEquals(1200 - 119 - 10, fit.records.count { fit.developerValue(it, "Alpha1") != null })
        assertEquals(1200 - 119, fit.records.count { fit.quality(it) != null })
        // Qualität und Wert stimmen mit den Samples überein
        for ((record, sample) in fit.records.zip(ride.samples)) {
            assertEquals(sample.alpha1Quality?.code, fit.quality(record))
        }

        // hrv: alle Roh-Intervalle in Reihenfolge, höchstens fünf je Nachricht, Artefakt unverändert
        assertTrue(fit.hrv.all { it.numTime in 1..5 })
        val decodedRr = fit.hrv.flatMap { m -> (0 until m.numTime).map { m.getTime(it).toDouble() * 1000.0 } }
        assertEquals(ride.beats.size, decodedRr.size)
        for (i in decodedRr.indices) assertEquals(ride.beats[i].rrMs, decodedRr[i], 0.6)
        assertEquals(ride.beats[500].rrMs, decodedRr[500], 0.6)
        // ganze Millisekunden, exakt zurücklesbar: Datei und App werten dieselbe Folge aus
        assertEquals(Alpha1Final.fitBeats(ride.beats, ride.samples).map { RobustDfa.quantize(it.rrMs) }, FitRrReader.read(file).toList())
        assertTrue(decodedRr[500] > 1.9 * decodedRr[499])

        // lap
        assertEquals(3, fit.laps.size)
        assertEquals(listOf(0, 1, 2), fit.laps.map { it.messageIndex })
        assertEquals(listOf(600f, 300f, 300f), fit.laps.map { it.totalTimerTime })
        assertEquals(listOf(LapTrigger.TIME, LapTrigger.TIME, LapTrigger.MANUAL), fit.laps.map { it.lapTrigger })
        assertEquals(150, fit.laps[0].avgPower)
        assertEquals(220, fit.laps[1].avgPower)
        assertEquals(startMs, fit.laps[0].startTime.date.time)
        assertEquals(startMs + 600_000, fit.laps[0].timestamp.date.time)
        assertEquals(startMs + 660_000, fit.laps[1].startTime.date.time)
        assertEquals(distances.last(), fit.laps.sumOf { it.totalDistance.toDouble() }, 0.1)
        // Trittfrequenz 0 zählt nicht in den Rundenschnitt
        assertEquals(90.toShort(), fit.laps[0].avgCadence)

        // session
        val session = fit.sessions.single()
        val expected = RideSummary.of(ride.samples, ftpW = 250)!!
        assertEquals(Sport.CYCLING, session.sport)
        assertEquals(SubSport.INDOOR_CYCLING, session.subSport)
        assertEquals(1200f, session.totalTimerTime)
        assertEquals(1260f, session.totalElapsedTime)
        assertEquals(distances.last(), session.totalDistance.toDouble(), 0.02)
        assertEquals(expected.avgSpeedMs, session.enhancedAvgSpeed.toDouble(), 0.001)
        assertEquals(expected.maxSpeedMs, session.enhancedMaxSpeed.toDouble(), 0.001)
        assertEquals(185, session.avgPower)
        assertEquals(220, session.maxPower)
        assertEquals(Math.round(expected.normalizedPowerW!!).toInt(), session.normalizedPower)
        assertTrue(session.normalizedPower > session.avgPower)
        assertEquals(Math.round(expected.avgHeartRate!!).toShort(), session.avgHeartRate)
        assertEquals(150.toShort(), session.maxHeartRate)
        assertEquals(3, session.numLaps)
        assertEquals(250, session.thresholdPower)
        assertEquals(startMs, session.startTime.date.time)
        assertTrue(session.trainingStressScore > 15f && session.trainingStressScore < 30f)

        // Timer-Ereignisse: Start, Stopp/Start um die Pause, Stopp am Ende
        assertEquals(
            listOf(EventType.START, EventType.STOP_ALL, EventType.START, EventType.STOP_ALL),
            fit.events.filter { it.event == Event.TIMER }.map { it.eventType },
        )
    }

    @Test
    fun `Dateikopf und Pruefsumme stimmen auch ohne SDK`() {
        val file = temp.newFile("crc.fit")
        FitExporter.write(file, ride())
        val bytes = file.readBytes()
        val headerSize = bytes[0].toInt() and 0xFF
        assertEquals(14, headerSize)
        assertEquals(".FIT", String(bytes, 8, 4, Charsets.US_ASCII))
        assertTrue("Protokoll 2.x wegen der Developer-Felder", (bytes[1].toInt() and 0xF0) == 0x20)
        val dataSize = FitStructure.u32(bytes, 4)
        assertEquals(bytes.size.toLong() - headerSize - 2, dataSize)
        assertEquals("Kopf-CRC", FitStructure.crc(bytes, 0, 12), FitStructure.u16(bytes, 12))
        assertEquals("Datei-CRC", FitStructure.crc(bytes, 0, bytes.size - 2), FitStructure.u16(bytes, bytes.size - 2))
    }

    @Test
    fun `virtuelle Aktivitaet, fehlende Sensorwerte und Einheit ohne Runden`() {
        val samples = (1..90).map {
            RideSample(startMs + it * 1000L, it, powerW = null, heartRate = null, cadence = null, speedMs = 0.0, distanceM = 0.0)
        }
        val file = temp.newFile("leer.fit")
        FitExporter.write(file, RideExport("Ohne Sensoren", samples, emptyList(), emptyList(), ftpW = 0, virtualActivity = true))
        val fit = DecodedFit(file)
        assertTrue(fit.integrityOk)
        assertEquals(90, fit.records.size)
        assertTrue(fit.records.all { it.power == null && it.heartRate == null && it.cadence == null })
        assertTrue(fit.hrv.isEmpty())
        assertEquals(1, fit.laps.size)
        assertEquals(LapTrigger.SESSION_END, fit.laps.single().lapTrigger)
        val session = fit.sessions.single()
        assertEquals(SubSport.VIRTUAL_ACTIVITY, session.subSport)
        assertNull(session.avgPower)
        assertNull(session.avgHeartRate)
        assertNull(session.thresholdPower)
        assertEquals(0f, session.totalDistance)
        assertFalse(fit.records.any { fit.developerValue(it, "Alpha1") != null })
    }
}
