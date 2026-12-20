package de.ergcockpit.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import de.ergcockpit.BuildConfig
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.dsp.ArtifactType
import de.ergcockpit.core.dsp.RrBeat
import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.ecg.EcgSnapshot
import de.ergcockpit.core.ecg.SnapshotReason
import de.ergcockpit.core.engine.Alpha1Final
import de.ergcockpit.core.engine.LapMark
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideMarker
import de.ergcockpit.core.engine.RideSample
import de.ergcockpit.core.engine.RideSummary
import de.ergcockpit.core.fit.FitExporter
import de.ergcockpit.core.fit.RideExport
import de.ergcockpit.core.workout.WorkoutFileImporter
import de.ergcockpit.data.db.AppDatabase
import de.ergcockpit.data.db.ArtifactMarkEntity
import de.ergcockpit.data.db.EcgSnapshotEntity
import de.ergcockpit.data.db.LapEntity
import de.ergcockpit.data.db.RideMarkerEntity
import de.ergcockpit.data.db.RrEntity
import de.ergcockpit.data.db.SampleEntity
import de.ergcockpit.data.db.SessionEntity
import de.ergcockpit.data.db.SessionStatus
import de.ergcockpit.data.db.WorkoutEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Ablage der FIT-Dateien im privaten Speicher der App und Weitergabe über das Teilen-Menü. */
class FitArchive(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "fit").apply { mkdirs() }
    private val exportDir: File get() = File(context.cacheDir, "export").apply { mkdirs() }

    fun newFile(startMs: Long, name: String): File {
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(startMs))
        val slug = name.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(40).ifEmpty { "Fahrt" }
        var file = File(dir, "${stamp}_$slug.fit")
        var n = 2
        // eine leere Datei (Rest eines Abbruchs aus älteren Versionen) wird wiederverwendet (Befund M12)
        while (file.exists() && file.length() > 0) file = File(dir, "${stamp}_${slug}_${n++}.fit")
        return file
    }

    fun file(name: String): File = File(dir, name)

    /**
     * Rohdaten der Brustkorbbewegung einer Fahrt (für die Nachprüfung der Atemfrequenz). Je Paket: Ankunftszeit
     * (int64 ms), Abtastrate (int16), Anzahl (int16), dann je Sample x, y, z als int16 in mG – Little Endian.
     */
    fun accFile(sessionId: Long): File = File(File(context.filesDir, "acc").apply { mkdirs() }, "session_$sessionId.acc")

    /** Ordner mit dem Diagnoseprotokoll einer Fahrt (siehe `DiagnosticsRecorder`); wird nicht angelegt. */
    fun diagDir(sessionId: Long): File = File(diagRoot, "session_$sessionId")

    val diagRoot: File get() = File(context.filesDir, "diag")

    /** leere Datei im Export-Zwischenspeicher (über das Teilen-Menü erreichbar) */
    fun exportFile(fileName: String): File = File(exportDir, fileName).apply { delete() }

    /** Schreibt einen Text (CSV) in den Export-Zwischenspeicher. */
    fun exportText(fileName: String, content: String): File = File(exportDir, fileName).apply { writeText(content) }

    fun exportBytes(fileName: String, content: ByteArray): File = File(exportDir, fileName).apply { writeBytes(content) }

    fun share(file: File, mimeType: String = "application/octet-stream") {
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Eine gespeicherte Fahrt mit allen Rohdaten. */
class StoredRide(
    val session: SessionEntity,
    val workout: Workout?,
    val samples: List<RideSample>,
    val beats: List<RrBeat>,
    val laps: List<LapMark>,
    val snapshots: List<EcgSnapshot>,
    val markers: List<RideMarker> = emptyList(),
) {
    fun export() = RideExport(
        name = session.workoutName,
        samples = samples,
        beats = beats,
        laps = laps,
        ftpW = session.ftpW,
        virtualActivity = session.virtualActivity,
        appVersion = BuildConfig.VERSION_CODE,
        markers = markers,
    )
}

/** Was die Engine seit dem letzten Schreiben Neues aufgezeichnet hat. */
class RecordingChunk(
    val firstSampleIndex: Int,
    val samples: List<RideSample>,
    val firstBeatIndex: Int,
    val beats: List<RrBeat>,
    val laps: List<LapMark>,
    val snapshots: List<EcgSnapshot>,
    val stepIndex: Int,
    val firstMarkerIndex: Int = 0,
    val markers: List<RideMarker> = emptyList(),
) {
    val isEmpty: Boolean get() = samples.isEmpty() && beats.isEmpty() && snapshots.isEmpty() && markers.isEmpty()
}

/**
 * Aufzeichnungen in der Datenbank. Während der Fahrt wird alle paar Sekunden in einer Transaktion
 * angehängt; stürzt die App ab, bleibt die Sitzung mit Status `RUNNING` stehen und lässt sich
 * beim nächsten Start in eine FIT-Datei überführen.
 */
class SessionRepository(private val db: AppDatabase, private val archive: FitArchive, private val json: Json) {

    fun observeAll(): Flow<List<SessionEntity>> = db.sessions().observeAll()

    /** Speichert die subjektive Anstrengung (RPE 1–10) einer Fahrt. */
    suspend fun setRpe(sessionId: Long, rpe: Int) = withContext(Dispatchers.IO) { db.sessions().setRpe(sessionId, rpe.coerceIn(1, 10)) }

    suspend fun unfinished(): List<SessionEntity> = db.sessions().unfinished()

    suspend fun create(workout: Workout, startMs: Long, ftpW: Int, virtualActivity: Boolean): Long = db.sessions().insert(
        SessionEntity(
            workoutId = workout.id,
            workoutName = workout.name,
            workoutJson = json.encodeToString(Workout.serializer(), workout),
            startMs = startMs,
            ftpW = ftpW,
            virtualActivity = virtualActivity,
        ),
    )

    suspend fun append(sessionId: Long, chunk: RecordingChunk) {
        if (chunk.isEmpty) return
        db.withTransaction {
            val rec = db.recording()
            if (chunk.samples.isNotEmpty()) {
                rec.insertSamples(chunk.samples.mapIndexed { i, s -> s.toEntity(sessionId, chunk.firstSampleIndex + i) })
            }
            if (chunk.beats.isNotEmpty()) {
                rec.insertRr(chunk.beats.mapIndexed { i, b -> RrEntity(sessionId, chunk.firstBeatIndex + i, b.timeMs, b.rrMs) })
                val marks = chunk.beats.mapIndexedNotNull { i, b ->
                    if (b.isArtifact) ArtifactMarkEntity(sessionId, chunk.firstBeatIndex + i, b.artifact.name) else null
                }
                if (marks.isNotEmpty()) rec.insertMarks(marks)
            }
            if (chunk.laps.isNotEmpty()) {
                rec.insertLaps(chunk.laps.map { LapEntity(sessionId, it.index, it.startSampleIndex, it.name, it.manual, it.stepIndex) })
            }
            if (chunk.snapshots.isNotEmpty()) rec.insertSnapshots(chunk.snapshots.map { it.toEntity(sessionId) })
            if (chunk.markers.isNotEmpty()) {
                rec.insertMarkers(chunk.markers.mapIndexed { i, m -> RideMarkerEntity(sessionId, chunk.firstMarkerIndex + i, m.timeMs, m.kind.code) })
            }
            db.sessions().progress(sessionId, chunk.stepIndex, chunk.firstSampleIndex + chunk.samples.size)
        }
    }

    suspend fun load(sessionId: Long): StoredRide? = withContext(Dispatchers.IO) {
        val session = db.sessions().byId(sessionId) ?: return@withContext null
        val rec = db.recording()
        val marks = rec.marks(sessionId).associate { it.rrIdx to it.type }
        val beats = rec.rr(sessionId).map { row ->
            val type = marks[row.idx]?.let { name -> ArtifactType.entries.firstOrNull { it.name == name } } ?: ArtifactType.NONE
            RrBeat(row.timeMs, row.rrMs, type)
        }
        var samples = rec.samples(sessionId).map { it.toSample() }
        // Fahrt von vor der robusten α1-Auswertung: einmal aus den Schlägen neu rechnen und speichern, damit
        // Diagramm, Kennzahlen und Schwellen-Regression dieselben Werte zeigen wie bei neuen Fahrten.
        // Die FIT-Dateien im Archiv, in Dokumente und in Drive bleiben unverändert.
        if (Alpha1Final.isLegacy(samples, beats)) {
            samples = Alpha1Final.apply(samples, beats)
            rec.insertSamples(samples.mapIndexed { i, s -> s.toEntity(sessionId, i) })
        }
        StoredRide(
            session = session,
            workout = runCatching { json.decodeFromString(Workout.serializer(), session.workoutJson) }.getOrNull(),
            samples = samples,
            beats = beats,
            laps = rec.laps(sessionId).map { LapMark(it.idx, it.startSampleIndex, it.name, it.manual, it.stepIndex) },
            snapshots = rec.snapshots(sessionId).map { it.toSnapshot() },
            markers = rec.markers(sessionId).mapNotNull { row -> MarkerKind.ofCode(row.kind)?.let { RideMarker(row.timeMs, it) } },
        )
    }

    /**
     * Schließt eine Sitzung aus den gespeicherten Daten ab: Kennzahlen berechnen, FIT-Datei schreiben.
     * Dient sowohl dem normalen Ende als auch der Wiederherstellung nach einem Absturz.
     *
     * @return die abgeschlossene Sitzung oder `null`, wenn nichts aufgezeichnet wurde (dann wird sie gelöscht)
     */
    suspend fun finalize(sessionId: Long, recovered: Boolean, throttledS: Int? = null): SessionEntity? = withContext(Dispatchers.IO) {
        val loaded = load(sessionId) ?: return@withContext null
        if (loaded.samples.isEmpty()) {
            db.sessions().delete(sessionId)
            return@withContext null
        }
        // DFA α1 aus allen gespeicherten Schlägen neu (dieselbe Folge wie in der FIT-Datei): Diagramm, Analyse
        // und Export zeigen danach die finalen Werte, auch nach einem Absturz.
        val finalSamples = Alpha1Final.apply(loaded.samples, loaded.beats)
        db.recording().insertSamples(finalSamples.mapIndexed { i, s -> s.toEntity(sessionId, i) })
        val ride = StoredRide(loaded.session, loaded.workout, finalSamples, loaded.beats, loaded.laps, loaded.snapshots, loaded.markers)
        val stats = RideSummary.of(ride.samples, ftpW = ride.session.ftpW)
        val file = ride.session.fitFile?.let(archive::file) ?: archive.newFile(ride.session.startMs, ride.session.workoutName)
        FitExporter.write(file, ride.export())
        val np = stats?.normalizedPowerW
        val done = ride.session.copy(
            endMs = ride.samples.last().timeMs,
            status = if (recovered) SessionStatus.RECOVERED else SessionStatus.FINISHED,
            fitFile = file.name,
            durationS = ride.samples.size,
            distanceM = ride.samples.last().distanceM,
            avgPowerW = stats?.avgPowerW,
            normalizedPowerW = np,
            tss = stats?.tss,
            avgHeartRate = stats?.avgHeartRate,
            workKj = stats?.workKj ?: 0.0,
            throttledS = throttledS ?: ride.samples.count { it.reductionW > 0 },
            beatCount = ride.beats.size,
            artifactCount = ride.beats.count { it.isArtifact },
        )
        db.sessions().update(done)
        done
    }

    suspend fun delete(sessionId: Long) = withContext(Dispatchers.IO) {
        db.sessions().byId(sessionId)?.fitFile?.let { archive.file(it).delete() }
        archive.accFile(sessionId).delete()
        archive.diagDir(sessionId).deleteRecursively()
        db.sessions().delete(sessionId)
    }

    fun fitFile(session: SessionEntity): File? = session.fitFile?.let(archive::file)?.takeIf { it.exists() }

    /** Rohdaten der Brustkorbbewegung einer Fahrt (siehe [FitArchive.accFile]). */
    fun accFile(sessionId: Long): File = archive.accFile(sessionId)
}

private fun RideSample.toEntity(sessionId: Long, idx: Int) = SampleEntity(
    sessionId, idx, timeMs, elapsedS, powerW, heartRate, cadence, speedMs, distanceM, targetW, baseTargetW,
    reductionW, alpha1, alpha1Quality?.code, respiration, stepIndex, lapIndex,
)

private fun SampleEntity.toSample() = RideSample(
    timeMs, elapsedS, powerW, heartRate, cadence, speedMs, distanceM, targetW, baseTargetW,
    reductionW, alpha1, alpha1Quality?.let { q -> Alpha1Quality.entries.firstOrNull { it.code == q } },
    respiration, stepIndex, lapIndex,
)

private fun EcgSnapshot.toEntity(sessionId: Long): EcgSnapshotEntity {
    val buffer = ByteBuffer.allocate(samplesUv.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    samplesUv.forEach(buffer::putInt)
    return EcgSnapshotEntity(
        sessionId = sessionId,
        eventTimeMs = eventTimeMs,
        startMs = startMs,
        sampleRateHz = sampleRateHz,
        samples = buffer.array(),
        reason = reason.name,
        powerW = powerW,
        heartRate = heartRate,
        beats = beats.joinToString("\n") { "${it.timeMs};${it.rrMs};${it.artifact.name}" },
    )
}

private fun EcgSnapshotEntity.toSnapshot(): EcgSnapshot {
    val buffer = ByteBuffer.wrap(samples).order(ByteOrder.LITTLE_ENDIAN)
    val values = IntArray(samples.size / 4) { buffer.getInt() }
    val parsedBeats = beats.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
        val parts = line.split(';')
        val time = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        val rr = parts.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
        RrBeat(time, rr, ArtifactType.entries.firstOrNull { it.name == parts.getOrNull(2) } ?: ArtifactType.NONE)
    }.toList()
    return EcgSnapshot(
        eventTimeMs = eventTimeMs,
        startMs = startMs,
        sampleRateHz = sampleRateHz,
        samplesUv = values,
        reason = SnapshotReason.entries.firstOrNull { it.name == reason } ?: SnapshotReason.MANUAL,
        powerW = powerW,
        heartRate = heartRate,
        beats = parsedBeats,
    )
}

/** Ein Workout aus der lokalen Bibliothek oder dem Kalender. */
class StoredWorkout(val workout: Workout, val fromCalendar: Boolean, val updatedMs: Long)

/** Lokale Workout-Bibliothek: importierte Dateien und der zuletzt abgerufene Intervals.icu-Kalender. */
class WorkoutRepository(private val db: AppDatabase, private val json: Json) {

    fun observeAll(): Flow<List<StoredWorkout>> = db.workouts().observeAll().map { rows ->
        rows.mapNotNull { row ->
            runCatching { json.decodeFromString(Workout.serializer(), row.json) }.getOrNull()
                ?.let { StoredWorkout(it, row.fromCalendar, row.updatedMs) }
        }
    }

    /**
     * Liest eine `.zwo`-, `.erg`- oder `.mrc`-Datei ein und legt sie in der Bibliothek ab.
     * @throws de.ergcockpit.core.workout.WorkoutParseException wenn die Datei nicht lesbar ist
     */
    suspend fun importFile(fileName: String, content: String, skipped: MutableList<String>? = null): Workout {
        val workout = WorkoutFileImporter.parse(fileName, content, skipped)
        db.workouts().upsert(listOf(workout.toEntity(fromCalendar = false)))
        return workout
    }

    suspend fun save(workout: Workout) = db.workouts().upsert(listOf(workout.toEntity(fromCalendar = false)))

    /** Ersetzt die Kalender-Einheiten durch den neuen Abruf. */
    suspend fun replaceCalendar(workouts: List<Workout>) = db.withTransaction {
        db.workouts().clearCalendar()
        db.workouts().upsert(workouts.map { it.toEntity(fromCalendar = true) })
    }

    suspend fun delete(id: String) = db.workouts().delete(id)

    private fun Workout.toEntity(fromCalendar: Boolean) = WorkoutEntity(
        id = id,
        name = name,
        source = source.name,
        plannedDate = plannedDate,
        json = json.encodeToString(Workout.serializer(), this),
        durationS = totalDurationS,
        updatedMs = System.currentTimeMillis(),
        fromCalendar = fromCalendar,
    )
}
