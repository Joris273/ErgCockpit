package de.ergcockpit.remote

import de.ergcockpit.data.AppLog
import de.ergcockpit.data.SessionRepository
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.db.SessionEntity
import de.ergcockpit.data.db.UploadDao
import de.ergcockpit.data.db.UploadEntity
import de.ergcockpit.data.db.UploadStatus
import de.ergcockpit.data.db.UploadTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * Lädt fertige FIT-Dateien zu Intervals.icu und Strava hoch und hält den Stand je Sitzung und
 * Ziel in der Datenbank fest. Jede Sitzung trägt eine feste `external_id`; ein versehentlich
 * doppelter Upload wird damit von den Diensten als Duplikat erkannt.
 */
class UploadCoordinator(
    private val scope: CoroutineScope,
    private val dao: UploadDao,
    private val sessions: SessionRepository,
    private val settings: SettingsStore,
    private val intervals: IntervalsApi,
    private val strava: StravaApi,
    private val log: AppLog,
) {
    private val lock = Mutex()

    fun observe(sessionId: Long): Flow<List<UploadEntity>> = dao.observe(sessionId)

    fun observeAll(): Flow<List<UploadEntity>> = dao.observeAll()

    /** Stößt die automatischen Uploads an, die in den Einstellungen eingeschaltet sind. */
    fun autoUpload(session: SessionEntity) {
        val s = settings.settings.value
        if (s.intervalsAutoUpload && intervals.configured) start(session.id, UploadTarget.INTERVALS)
        if (s.stravaAutoUpload && strava.connected) start(session.id, UploadTarget.STRAVA)
    }

    fun start(sessionId: Long, target: String) {
        scope.launch {
            dao.upsert(UploadEntity(sessionId, target, UploadStatus.PENDING, updatedMs = System.currentTimeMillis()))
            process(sessionId, target)
        }
    }

    /** Nach einem App-Start: unterbrochene Uploads erneut versuchen. */
    fun resumePending() {
        scope.launch {
            dao.resetRunning()
            dao.pending().forEach { process(it.sessionId, it.target) }
        }
    }

    private suspend fun process(sessionId: Long, target: String) = lock.withLock {
        val previous = dao.find(sessionId, target)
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
            log.info(TAG, "Upload $target für Sitzung $sessionId abgeschlossen")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn(TAG, "Upload $target fehlgeschlagen: ${e.message}")
            save(UploadStatus.FAILED, message = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun describe(session: SessionEntity): String = buildString {
        append("ErgCockpit")
        session.normalizedPowerW?.let { append(String.format(Locale.GERMANY, " · NP %.0f W", it)) }
        session.tss?.let { append(String.format(Locale.GERMANY, " · TSS %.0f", it)) }
        if (session.throttledS > 0) append(" · HR+ ${session.throttledS / 60} min aktiv")
    }

    private companion object {
        const val TAG = "Upload"
        const val DFA_CHECK_DELAY_MS = 8000L
    }
}
