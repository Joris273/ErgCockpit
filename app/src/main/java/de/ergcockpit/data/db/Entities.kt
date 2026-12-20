package de.ergcockpit.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Status einer Aufzeichnung. `RUNNING` nach einem App-Start bedeutet: abgebrochen, wiederherstellbar. */
object SessionStatus {
    const val RUNNING = "RUNNING"
    const val FINISHED = "FINISHED"
    const val RECOVERED = "RECOVERED"
}

@Entity(tableName = "session")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val workoutId: String,
    val workoutName: String,
    /** das gefahrene Workout als JSON, damit Analyse und Wiederaufnahme ohne Bibliothek auskommen */
    val workoutJson: String,
    val startMs: Long,
    val endMs: Long? = null,
    val status: String = SessionStatus.RUNNING,
    val ftpW: Int,
    val virtualActivity: Boolean = false,
    val fitFile: String? = null,
    val durationS: Int = 0,
    val distanceM: Double = 0.0,
    val avgPowerW: Double? = null,
    val normalizedPowerW: Double? = null,
    val tss: Double? = null,
    val avgHeartRate: Double? = null,
    val workKj: Double = 0.0,
    val throttledS: Int = 0,
    val beatCount: Int = 0,
    val artifactCount: Int = 0,
    val lastStepIndex: Int = 0,
    /** subjektive Anstrengung (RPE 1–10) nach der Fahrt; `null` = nicht angegeben */
    val rpe: Int? = null,
)

private const val CASCADE = ForeignKey.CASCADE

@Entity(
    tableName = "sample",
    primaryKeys = ["sessionId", "idx"],
    foreignKeys = [ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = CASCADE)],
)
data class SampleEntity(
    val sessionId: Long,
    val idx: Int,
    val timeMs: Long,
    val elapsedS: Int,
    val powerW: Int?,
    val heartRate: Int?,
    val cadence: Int?,
    val speedMs: Double,
    val distanceM: Double,
    val targetW: Int?,
    val baseTargetW: Int?,
    val reductionW: Int,
    /** finaler robuster α1 (Vollrechnung beim Abschluss); leer bei „ungültig“ */
    val alpha1: Double?,
    /** Qualität des α1-Fensters: 0 ungültig, 1 eingeschränkt, 2 gut ([de.ergcockpit.core.dsp.robust.Alpha1Quality.code]) */
    val alpha1Quality: Int?,
    val respiration: Double?,
    val stepIndex: Int,
    val lapIndex: Int,
)

/** Ereignismarke der Fahrt (Seufzer, Atem anhalten, Trinken, Metronom an/aus). */
@Entity(
    tableName = "ride_marker",
    primaryKeys = ["sessionId", "idx"],
    foreignKeys = [ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = CASCADE)],
)
data class RideMarkerEntity(
    val sessionId: Long,
    val idx: Int,
    val timeMs: Long,
    /** [de.ergcockpit.core.engine.MarkerKind.code] */
    val kind: Int,
)

/** Ein R-R-Intervall, roh wie vom Gurt geliefert. Diese Tabelle wird nie korrigiert. */
@Entity(
    tableName = "rr_interval",
    primaryKeys = ["sessionId", "idx"],
    foreignKeys = [ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = CASCADE)],
)
data class RrEntity(
    val sessionId: Long,
    val idx: Int,
    val timeMs: Long,
    val rrMs: Double,
)

/** Markierung eines R-R-Intervalls als Artefakt; getrennt von den Rohwerten gespeichert. */
@Entity(
    tableName = "artifact_mark",
    primaryKeys = ["sessionId", "rrIdx"],
    foreignKeys = [ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = CASCADE)],
)
data class ArtifactMarkEntity(
    val sessionId: Long,
    val rrIdx: Int,
    val type: String,
)

@Entity(
    tableName = "lap",
    primaryKeys = ["sessionId", "idx"],
    foreignKeys = [ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = CASCADE)],
)
data class LapEntity(
    val sessionId: Long,
    val idx: Int,
    val startSampleIndex: Int,
    val name: String,
    val manual: Boolean,
    val stepIndex: Int?,
)

@Entity(
    tableName = "ecg_snapshot",
    foreignKeys = [ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = CASCADE)],
    indices = [Index("sessionId")],
)
data class EcgSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val eventTimeMs: Long,
    val startMs: Long,
    val sampleRateHz: Int,
    /** Samples in µV, je 4 Byte Little Endian */
    val samples: ByteArray,
    val reason: String,
    val powerW: Int?,
    val heartRate: Int?,
    /** R-R-Intervalle im Ausschnitt: `zeitMs;rrMs;Typ` je Zeile */
    val beats: String,
) {
    override fun equals(other: Any?): Boolean = other is EcgSnapshotEntity && other.id == id && other.eventTimeMs == eventTimeMs
    override fun hashCode(): Int = 31 * id.hashCode() + eventTimeMs.hashCode()
}

@Entity(tableName = "workout")
data class WorkoutEntity(
    @PrimaryKey val id: String,
    val name: String,
    val source: String,
    /** `yyyy-MM-dd` bei Einheiten aus dem Kalender, sonst `null` */
    val plannedDate: String?,
    val json: String,
    val durationS: Int?,
    val updatedMs: Long,
    /** `true`: stammt aus dem Intervals.icu-Kalender und wird beim Abgleich ersetzt */
    val fromCalendar: Boolean,
)

object UploadTarget {
    const val INTERVALS = "INTERVALS"
    const val STRAVA = "STRAVA"

    /** Sicherung der FIT-Datei nach Dokumente/ErgCockpit auf dem Gerät */
    const val LOCAL_FIT = "LOCAL_FIT"

    /** Sicherung der FIT-Datei in den Drive-Unterordner */
    const val DRIVE_FIT = "DRIVE_FIT"

    /** Übertragung der RPE an die hochgeladene Intervals.icu-Aktivität (`icu_rpe`) */
    const val INTERVALS_RPE = "INTERVALS_RPE"

    fun isBackup(target: String) = target == LOCAL_FIT || target == DRIVE_FIT

    /** echter Upload einer Aktivität (Intervals.icu oder Strava) */
    fun isActivityUpload(target: String) = target == INTERVALS || target == STRAVA

    /** Kurzname für die Anzeige */
    fun label(target: String) = when (target) {
        INTERVALS -> "Intervals.icu"
        STRAVA -> "Strava"
        LOCAL_FIT -> "Dokumente"
        DRIVE_FIT -> "Drive"
        INTERVALS_RPE -> "RPE → Intervals.icu"
        else -> target
    }
}

object UploadStatus {
    const val PENDING = "PENDING"
    const val RUNNING = "RUNNING"
    const val DONE = "DONE"
    const val FAILED = "FAILED"
}

@Entity(
    tableName = "upload",
    primaryKeys = ["sessionId", "target"],
    foreignKeys = [ForeignKey(SessionEntity::class, ["id"], ["sessionId"], onDelete = CASCADE)],
)
data class UploadEntity(
    val sessionId: Long,
    val target: String,
    val status: String = UploadStatus.PENDING,
    /** Kennung der Aktivität beim Dienst (Strava: 64 Bit, deshalb als Text) */
    val remoteId: String? = null,
    val message: String? = null,
    val attempts: Int = 0,
    val updatedMs: Long = 0,
)

@Entity(tableName = "event_log", indices = [Index("timeMs")])
data class EventLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long?,
    val timeMs: Long,
    val level: String,
    val tag: String,
    val message: String,
)
