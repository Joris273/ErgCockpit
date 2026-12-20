package de.ergcockpit.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Update
    suspend fun update(session: SessionEntity)

    @Query("SELECT * FROM session WHERE id = :id")
    suspend fun byId(id: Long): SessionEntity?

    @Query("SELECT * FROM session ORDER BY startMs DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM session ORDER BY startMs DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<SessionEntity>

    @Query("SELECT * FROM session WHERE status = 'RUNNING' ORDER BY startMs DESC")
    suspend fun unfinished(): List<SessionEntity>

    @Query("UPDATE session SET lastStepIndex = :stepIndex, durationS = :durationS WHERE id = :id")
    suspend fun progress(id: Long, stepIndex: Int, durationS: Int)

    @Query("UPDATE session SET rpe = :rpe WHERE id = :id")
    suspend fun setRpe(id: Long, rpe: Int?)

    @Query("DELETE FROM session WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface RecordingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSamples(rows: List<SampleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRr(rows: List<RrEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMarks(rows: List<ArtifactMarkEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLaps(rows: List<LapEntity>)

    @Insert
    suspend fun insertSnapshots(rows: List<EcgSnapshotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMarkers(rows: List<RideMarkerEntity>)

    @Query("SELECT * FROM ride_marker WHERE sessionId = :sessionId ORDER BY idx")
    suspend fun markers(sessionId: Long): List<RideMarkerEntity>

    @Query("SELECT * FROM sample WHERE sessionId = :sessionId ORDER BY idx")
    suspend fun samples(sessionId: Long): List<SampleEntity>

    @Query("SELECT * FROM rr_interval WHERE sessionId = :sessionId ORDER BY idx")
    suspend fun rr(sessionId: Long): List<RrEntity>

    @Query("SELECT * FROM artifact_mark WHERE sessionId = :sessionId")
    suspend fun marks(sessionId: Long): List<ArtifactMarkEntity>

    @Query("SELECT * FROM lap WHERE sessionId = :sessionId ORDER BY idx")
    suspend fun laps(sessionId: Long): List<LapEntity>

    @Query("SELECT * FROM ecg_snapshot WHERE sessionId = :sessionId ORDER BY eventTimeMs")
    suspend fun snapshots(sessionId: Long): List<EcgSnapshotEntity>
}

@Dao
interface WorkoutDao {
    @Upsert
    suspend fun upsert(rows: List<WorkoutEntity>)

    @Query("SELECT * FROM workout ORDER BY plannedDate IS NULL, plannedDate, name")
    fun observeAll(): Flow<List<WorkoutEntity>>

    @Query("SELECT * FROM workout WHERE id = :id")
    suspend fun byId(id: String): WorkoutEntity?

    @Query("DELETE FROM workout WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM workout WHERE fromCalendar = 1")
    suspend fun clearCalendar()
}

@Dao
interface UploadDao {
    @Upsert
    suspend fun upsert(row: UploadEntity)

    @Query("SELECT * FROM upload WHERE sessionId = :sessionId")
    fun observe(sessionId: Long): Flow<List<UploadEntity>>

    @Query("SELECT * FROM upload")
    fun observeAll(): Flow<List<UploadEntity>>

    @Query("SELECT * FROM upload WHERE sessionId = :sessionId AND target = :target")
    suspend fun find(sessionId: Long, target: String): UploadEntity?

    /** nach einem App-Abbruch hängen gebliebene Uploads wieder als offen markieren */
    @Query("UPDATE upload SET status = 'PENDING' WHERE status = 'RUNNING'")
    suspend fun resetRunning()

    @Query("SELECT * FROM upload ORDER BY sessionId, target")
    suspend fun all(): List<UploadEntity>

    @Query("SELECT * FROM upload WHERE status = 'PENDING'")
    suspend fun pending(): List<UploadEntity>
}

@Dao
interface EventLogDao {
    @Insert
    suspend fun insert(row: EventLogEntity)

    @Query("SELECT * FROM event_log ORDER BY id DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<EventLogEntity>>

    @Query("SELECT * FROM event_log ORDER BY id")
    suspend fun all(): List<EventLogEntity>

    @Query("DELETE FROM event_log WHERE id < (SELECT MAX(id) FROM event_log) - :keep")
    suspend fun prune(keep: Int)
}

@Database(
    entities = [
        SessionEntity::class, SampleEntity::class, RrEntity::class, ArtifactMarkEntity::class,
        LapEntity::class, EcgSnapshotEntity::class, WorkoutEntity::class, UploadEntity::class,
        EventLogEntity::class, RideMarkerEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun sessions(): SessionDao
    abstract fun recording(): RecordingDao
    abstract fun workouts(): WorkoutDao
    abstract fun uploads(): UploadDao
    abstract fun eventLog(): EventLogDao

    companion object {
        /** Version 2: RPE je Fahrt */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE session ADD COLUMN rpe INTEGER")
            }
        }

        /**
         * Version 3: robuster DFA α1 – Spalte `artifactPct` entfällt, `alpha1Quality` kommt hinzu. SQLite kann
         * Spalten erst ab 3.35 löschen (minSdk 31 hat 3.32), daher wird die Tabelle neu angelegt. Alte Fahrten
         * behalten ihre α1-Werte ohne Qualitätsangabe.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sample_new` (`sessionId` INTEGER NOT NULL, `idx` INTEGER NOT NULL, " +
                        "`timeMs` INTEGER NOT NULL, `elapsedS` INTEGER NOT NULL, `powerW` INTEGER, `heartRate` INTEGER, " +
                        "`cadence` INTEGER, `speedMs` REAL NOT NULL, `distanceM` REAL NOT NULL, `targetW` INTEGER, " +
                        "`baseTargetW` INTEGER, `reductionW` INTEGER NOT NULL, `alpha1` REAL, `alpha1Quality` INTEGER, " +
                        "`respiration` REAL, `stepIndex` INTEGER NOT NULL, `lapIndex` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`sessionId`, `idx`), FOREIGN KEY(`sessionId`) REFERENCES `session`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL(
                    "INSERT INTO `sample_new` (sessionId, idx, timeMs, elapsedS, powerW, heartRate, cadence, speedMs, " +
                        "distanceM, targetW, baseTargetW, reductionW, alpha1, alpha1Quality, respiration, stepIndex, lapIndex) " +
                        "SELECT sessionId, idx, timeMs, elapsedS, powerW, heartRate, cadence, speedMs, distanceM, targetW, " +
                        "baseTargetW, reductionW, alpha1, NULL, respiration, stepIndex, lapIndex FROM `sample`",
                )
                db.execSQL("DROP TABLE `sample`")
                db.execSQL("ALTER TABLE `sample_new` RENAME TO `sample`")
            }
        }

        /** Version 4: Ereignismarken je Fahrt */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ride_marker` (`sessionId` INTEGER NOT NULL, `idx` INTEGER NOT NULL, " +
                        "`timeMs` INTEGER NOT NULL, `kind` INTEGER NOT NULL, PRIMARY KEY(`sessionId`, `idx`), " +
                        "FOREIGN KEY(`sessionId`) REFERENCES `session`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
            }
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "ergcockpit.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()
    }
}
