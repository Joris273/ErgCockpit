package de.ergcockpit.remote

import de.ergcockpit.data.AppLog
import de.ergcockpit.data.LocalFitBackup
import de.ergcockpit.data.SessionRepository
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.db.SessionEntity
import de.ergcockpit.data.db.UploadDao
import de.ergcockpit.data.db.UploadEntity
import de.ergcockpit.data.db.UploadStatus
import de.ergcockpit.data.db.UploadTarget
import de.ergcockpit.drive.DriveUnreachableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Lädt fertige FIT-Dateien zu Intervals.icu und Strava hoch, sichert sie nach `Documents/ErgCockpit` und in
 * den Drive-Unterordner und hält den Stand je Sitzung und Ziel in der Datenbank fest. Jede Sitzung trägt eine
 * feste `external_id`; ein versehentlich doppelter Upload wird damit von den Diensten als Duplikat erkannt.
 *
 * Die Sicherungen laufen vor den Uploads. Ist Drive nicht erreichbar, bleibt die Sicherung offen und wird beim
 * nächsten App-Start und nach der nächsten Fahrt erneut versucht.
 */
class UploadCoordinator(
    private val scope: CoroutineScope,
    private val dao: UploadDao,
    private val sessions: SessionRepository,
    private val settings: SettingsStore,
    private val intervals: IntervalsApi,
    private val strava: StravaApi,
    private val log: AppLog,
    private val localBackup: LocalFitBackup,
    private val driveBackup: FitDriveBackup,
) {
    private val lock = Mutex()

    fun observe(sessionId: Long): Flow<List<UploadEntity>> = dao.observe(sessionId)

    fun observeAll(): Flow<List<UploadEntity>> = dao.observeAll()

    /** Ob die Drive-Sicherung gerade möglich ist (für Knöpfe und Hinweise). */
    val driveBackupReady: Boolean get() = driveBackup.driveReady

    /** Stößt Sicherungen und automatische Uploads an, die in den Einstellungen eingeschaltet sind. */
    fun autoUpload(session: SessionEntity) {
        val s = settings.settings.value
        backup(session)
        if (s.intervalsAutoUpload && intervals.configured) start(session.id, UploadTarget.INTERVALS)
        if (s.stravaAutoUpload && strava.connected) start(session.id, UploadTarget.STRAVA)
        // Sicherungen früherer Fahrten, die auf das Netz warten, gleich mit nachholen
        scope.launch {
            dao.pending()
                .filter { UploadTarget.isBackup(it.target) && it.sessionId != session.id }
                .forEach { process(it.sessionId, it.target, force = false) }
        }
    }

    /** Nur die eingeschalteten Sicherungen, z. B. für eine wiederhergestellte Fahrt (die nicht automatisch hochgeladen wird). */
    fun backup(session: SessionEntity) {
        val s = settings.settings.value
        if (s.backupLocal) start(session.id, UploadTarget.LOCAL_FIT)
        if (s.backupDrive && driveBackup.driveReady) start(session.id, UploadTarget.DRIVE_FIT)
    }

    fun start(sessionId: Long, target: String) {
        scope.launch {
            dao.upsert(UploadEntity(sessionId, target, UploadStatus.PENDING, updatedMs = System.currentTimeMillis()))
            process(sessionId, target)
        }
    }

    /**
     * Sichert alle gespeicherten Fahrten, die noch keine erfolgreiche Sicherung haben, an die eingeschalteten
     * Ziele (Drive nur, wenn verbunden).
     *
     * @return Zahl der angestoßenen Sicherungen
     */
    suspend fun backupAll(): Int {
        val s = settings.settings.value
        val targets = buildList {
            if (s.backupLocal) add(UploadTarget.LOCAL_FIT)
            if (s.backupDrive && driveBackup.driveReady) add(UploadTarget.DRIVE_FIT)
        }
        var started = 0
        for (session in sessions.observeAll().first()) {
            if (sessions.fitFile(session) == null) continue
            for (target in targets) {
                val previous = dao.find(session.id, target)
                if (previous?.status == UploadStatus.DONE || previous?.status == UploadStatus.RUNNING) continue
                start(session.id, target)
                started++
            }
        }
        return started
    }

    /** Nach einem App-Start: unterbrochene Uploads und wartende Sicherungen erneut versuchen. */
    fun resumePending() {
        scope.launch {
            dao.resetRunning()
            dao.pending().forEach { process(it.sessionId, it.target, force = false) }
        }
    }

    /** @param force `false`: ein inzwischen erledigtes Ziel nicht noch einmal ausführen */
    private suspend fun process(sessionId: Long, target: String, force: Boolean = true) = lock.withLock {
        val previous = dao.find(sessionId, target)
        if (!force && previous?.status == UploadStatus.DONE) return@withLock
        val attempts = (previous?.attempts ?: 0) + 1
        suspend fun save(status: String, remoteId: String? = previous?.remoteId, message: String? = null) =
            dao.upsert(UploadEntity(sessionId, target, status, remoteId, message, attempts, System.currentTimeMillis()))

        val session = sessions.observeAll().first().firstOrNull { it.id == sessionId }
        val file = session?.let(sessions::fitFile)
        if (session == null || file == null) {
            save(UploadStatus.FAILED, message = "FIT-Datei nicht gefunden")
            return@withLock
        }
        save(UploadStatus.RUNNING)
        val externalId = "ergcockpit-${session.startMs}"
        try {
            when (target) {
                UploadTarget.LOCAL_FIT -> {
                    val where = withContext(Dispatchers.IO) { localBackup.copy(file) }
                    save(UploadStatus.DONE, message = "gesichert in $where")
                }
                UploadTarget.DRIVE_FIT -> {
                    if (!driveBackup.driveReady) {
                        save(UploadStatus.FAILED, message = "Google Drive nicht verbunden (Einstellungen › Konten)")
                        return@withLock
                    }
                    val where = withContext(Dispatchers.IO) { driveBackup.backupFit(file) }
                    save(UploadStatus.DONE, message = "gesichert in Drive: $where")
                }
                UploadTarget.INTERVALS -> {
                    val id = intervals.upload(file, session.workoutName, externalId)
                    save(UploadStatus.DONE, id, "hochgeladen")
                    // Kontrolle: hat Intervals.icu das DFA-Feld der Datei als Stream übernommen?
                    delay(DFA_CHECK_DELAY_MS)
                    val message = when (intervals.hasDfaStream(id)) {
                        true -> "hochgeladen, DFA a1 erkannt"
                        false -> "hochgeladen, DFA a1 (noch) nicht als Stream sichtbar"
                        null -> "hochgeladen"
                    }
                    save(UploadStatus.DONE, id, message)
                }
                UploadTarget.STRAVA -> {
                    val virtual = settings.settings.value.stravaVirtualRide
                    val started = strava.upload(file, session.workoutName, describe(session), externalId, virtual)
                    save(UploadStatus.RUNNING, started.id, "wird von Strava verarbeitet")
                    val result = strava.awaitUpload(started)
                    when {
                        result.activityId != null -> save(UploadStatus.DONE, result.activityId, "hochgeladen")
                        result.error != null && result.error.contains("duplicate", ignoreCase = true) ->
                            save(UploadStatus.DONE, result.id, "bereits vorhanden")
                        result.error != null -> save(UploadStatus.FAILED, result.id, result.error)
                        else -> save(UploadStatus.PENDING, result.id, "Strava verarbeitet noch")
                    }
                }
                else -> save(UploadStatus.FAILED, message = "unbekanntes Ziel")
            }
            log.info(TAG, "${UploadTarget.label(target)} für Sitzung $sessionId abgeschlossen")
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveUnreachableException) {
            log.warn(TAG, "Drive-Sicherung wartet: ${e.message}")
            save(UploadStatus.PENDING, message = WAITING_MESSAGE)
        } catch (e: Exception) {
            log.warn(TAG, "${UploadTarget.label(target)} fehlgeschlagen: ${e.message}")
            save(UploadStatus.FAILED, message = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun describe(session: SessionEntity): String = buildString {
        append("ErgCockpit")
        session.normalizedPowerW?.let { append(String.format(Locale.GERMANY, " · NP %.0f W", it)) }
        session.tss?.let { append(String.format(Locale.GERMANY, " · TSS %.0f", it)) }
        if (session.throttledS > 0) append(" · HR+ ${session.throttledS / 60} min aktiv")
    }

    companion object {
        private const val TAG = "Upload"
        private const val DFA_CHECK_DELAY_MS = 8000L

        /** Meldung einer Sicherung, die auf das Netz wartet (Status PENDING, aber nicht in Arbeit) */
        const val WAITING_MESSAGE = "wartet (kein Netz oder Drive ausgelastet) – neuer Versuch beim nächsten App-Start oder nach der nächsten Fahrt"
    }
}
