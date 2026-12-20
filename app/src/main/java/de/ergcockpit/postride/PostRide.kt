package de.ergcockpit.postride

import android.content.Context
import de.ergcockpit.BuildConfig
import de.ergcockpit.data.AppLog
import de.ergcockpit.data.SecretStore
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.drive.AuthCancelledException
import de.ergcockpit.drive.DriveException
import de.ergcockpit.drive.DriveFile
import de.ergcockpit.drive.DriveStore
import de.ergcockpit.drive.DriveSync
import de.ergcockpit.drive.DriveToken
import de.ergcockpit.drive.OAuthClient
import de.ergcockpit.export.IcuHttpApi
import de.ergcockpit.export.PostRideExport
import de.ergcockpit.export.PostRideResult
import de.ergcockpit.remote.FitDriveBackup
import de.ergcockpit.remote.Secrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** Zustand der Google-Drive-Anbindung. */
enum class DriveStatus {
    /** kein OAuth-Client vorhanden (weder aus dem Build noch in den Einstellungen) */
    NO_CLIENT,
    DISCONNECTED,

    /** Anmeldung läuft im Browser */
    WAITING,
    CONNECTED,

    /** Google hat die gespeicherte Anmeldung abgelehnt: neu verbinden */
    EXPIRED,
}

/**
 * Zustand des Knopfs „Nach dem Training“.
 *
 * @param progress Fortschritt 0..1 während des Laufs
 * @param status laufende Meldung („Lade Aktivitätenliste …“)
 * @param summary Abschlusszeile des letzten Laufs
 * @param details Zeilen je Datei und Hinweis des letzten Laufs
 * @param quickMarkdown Quick-Export des letzten Laufs zum Teilen, sofern es einen gab
 */
data class PostRideState(
    val running: Boolean = false,
    val progress: Float = 0f,
    val status: String = "",
    val summary: String = "",
    val error: Boolean = false,
    val details: List<String> = emptyList(),
    val quickMarkdown: String? = null,
    val finishedMs: Long = 0,
)

/**
 * Ergebnis der Ordnerprüfung für die Anzeige.
 *
 * @param checking Prüfung läuft
 * @param lines Klartext des Ergebnisses
 * @param missing der Ordner wurde nicht gefunden (dann darf er ausdrücklich angelegt werden)
 */
data class FolderState(
    val checking: Boolean = false,
    val ok: Boolean = false,
    val missing: Boolean = false,
    val lines: List<String> = emptyList(),
)

/** Token und gemerkte Datei-IDs des Drive-Abgleichs im verschlüsselten Speicher der App. */
class SecretDriveStore(private val secrets: Secrets) : DriveStore {
    override fun loadToken(): DriveToken? {
        val text = secrets.get(KEY_TOKEN) ?: return null
        return try {
            val o = JSONObject(text)
            DriveToken(
                accessToken = o.optString("access").ifEmpty { null },
                refreshToken = o.optString("refresh").ifEmpty { null },
                expiryTimeMs = o.optLong("expiry"),
                refreshRejected = o.optBoolean("rejected"),
            )
        } catch (e: Exception) {
            null
        }
    }

    override fun saveToken(token: DriveToken) {
        val o = JSONObject()
        o.put("access", token.accessToken ?: "")
        o.put("refresh", token.refreshToken ?: "")
        o.put("expiry", token.expiryTimeMs)
        o.put("rejected", token.refreshRejected)
        secrets.put(KEY_TOKEN, o.toString())
    }

    override fun clearToken() = secrets.put(KEY_TOKEN, null)

    override fun loadFileIds(): Map<String, String> {
        val text = secrets.get(KEY_IDS) ?: return emptyMap()
        return try {
            val o = JSONObject(text)
            o.keys().asSequence().associateWith { o.getString(it) }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    override fun saveFileIds(ids: Map<String, String>) {
        val o = JSONObject()
        ids.forEach { (k, v) -> o.put(k, v) }
        secrets.put(KEY_IDS, o.toString())
    }

    private companion object {
        const val KEY_TOKEN = "drive_token"
        const val KEY_IDS = "drive_file_ids"
    }
}

/**
 * Der Knopf „Nach dem Training“: holt die Einheiten der letzten Tage und den Verlauf von Intervals.icu, baut
 * daraus die Berichte für die Auswertung (Quick-Export, Historie, Detailarchiv, Trainingsplan) und legt sie im
 * Google-Drive-Ordner ab. Die Berechnung selbst liegt in den Modulen `export`, `plan` und `report`.
 *
 * Der Verlauf wird in `intervals_history_cache.json` gehalten, damit jeder weitere Lauf nur Neues lädt.
 */
class PostRideCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val secrets: Secrets,
    private val settings: SettingsStore,
    private val log: AppLog,
) : FitDriveBackup {
    private val store = SecretDriveStore(secrets)
    private val current = MutableStateFlow(PostRideState())
    val state: StateFlow<PostRideState> get() = current
    private val driveState = MutableStateFlow(DriveStatus.DISCONNECTED)
    val drive: StateFlow<DriveStatus> get() = driveState
    private val folderState = MutableStateFlow(FolderState())
    val folder: StateFlow<FolderState> get() = folderState

    private var job: Job? = null
    private var authJob: Job? = null

    @Volatile
    private var cancelRequested = false

    init {
        refreshDrive()
    }

    /** OAuth-Client: zuerst der in den Einstellungen hinterlegte, sonst der aus dem Build. */
    private fun client(): OAuthClient? {
        secrets.get(KEY_CLIENT_JSON)?.takeIf { it.isNotBlank() }?.let { json ->
            runCatching { OAuthClient.fromInput(json) }.getOrNull()?.let { return it }
        }
        if (BuildConfig.DRIVE_CLIENT_ID.isBlank() || BuildConfig.DRIVE_CLIENT_SECRET.isBlank()) return null
        return OAuthClient(BuildConfig.DRIVE_CLIENT_ID, BuildConfig.DRIVE_CLIENT_SECRET)
    }

    val hasOwnClient: Boolean get() = !secrets.get(KEY_CLIENT_JSON).isNullOrBlank()

    override val driveReady: Boolean
        get() = client()?.let { DriveSync(store, it).isConnected() } == true

    /**
     * Sichert eine FIT-Datei in den Unterordner [FIT_SUBFOLDER] des eingestellten Drive-Ordners. Der
     * Hauptordner wird wie beim Abgleich nie still angelegt; den Unterordner legt die App bei Bedarf an.
     */
    override fun backupFit(file: File): String = uploadToSubfolder(file, FIT_SUBFOLDER, FIT_MIME)

    /**
     * Legt ein Diagnosepaket (ZIP) im Unterordner [DRIVE_DIAG_SUBFOLDER] des eingestellten Drive-Ordners ab oder
     * überschreibt das gleichnamige. Blockiert; wirft `DriveException`, wenn es nicht gelingt.
     *
     * @return angezeigter Ablageort
     */
    fun uploadDiagnostics(file: File): String = uploadToSubfolder(file, DRIVE_DIAG_SUBFOLDER, "application/zip")

    private fun uploadToSubfolder(file: File, subfolder: String, mimeType: String): String {
        val c = client() ?: throw DriveException("Kein Google-OAuth-Client hinterlegt.")
        val sync = DriveSync(store, c)
        val s = settings.settings.value
        val name = s.driveFolderName.trim().ifEmpty { DEFAULT_FOLDER }
        val logLine: (String) -> Unit = { log.info(TAG, it) }
        try {
            val parent = s.driveFolderId.trim().ifEmpty { null }
                ?: sync.getOrCreateFolder(name, logLine, allowCreate = false)
            val sub = sync.getOrCreateFolder(subfolder, logLine, allowCreate = true, parentId = parent)
            sync.uploadOrUpdateBytes(file.name, file.readBytes(), mimeType, sub, logLine)
            return "$name/$subfolder"
        } finally {
            // eine von Google abgelehnte Anmeldung sofort in den Einstellungen sichtbar machen
            refreshDrive()
        }
    }

    private fun refreshDrive() {
        if (authJob?.isActive == true) return
        val c = client()
        val sync = DriveSync(store, c)
        driveState.value = when {
            c == null -> DriveStatus.NO_CLIENT
            sync.isLoginExpired() -> DriveStatus.EXPIRED
            sync.isConnected() -> DriveStatus.CONNECTED
            else -> DriveStatus.DISCONNECTED
        }
    }

    /**
     * Hinterlegt einen eigenen OAuth-Client (Inhalt der `client_secret.json`, Typ Desktop-App); leer entfernt
     * ihn wieder. Ein Wechsel trennt die bestehende Anmeldung, weil ein Token nur zu seinem Client passt.
     *
     * @return `null` oder die Fehlermeldung zur Eingabe
     */
    fun setClientJson(json: String): String? {
        val text = json.trim()
        if (text.isNotEmpty()) {
            try {
                OAuthClient.fromInput(text)
            } catch (e: Exception) {
                return e.message ?: "Eingabe nicht lesbar"
            }
        }
        secrets.put(KEY_CLIENT_JSON, text.ifEmpty { null })
        store.clearToken()
        refreshDrive()
        return null
    }

    /** Startet die Google-Anmeldung; [openBrowser] öffnet die Anmeldeseite (auf dem Hauptthread). */
    fun connectDrive(openBrowser: (String) -> Unit, notify: (String) -> Unit) {
        if (authJob?.isActive == true) return
        val c = client()
        if (c == null) {
            notify("Kein Google-OAuth-Client hinterlegt")
            return
        }
        authJob = scope.launch(Dispatchers.IO) {
            val sync = DriveSync(store, c)
            val message = try {
                val pending = sync.beginAuth()
                driveState.value = DriveStatus.WAITING
                withContext(Dispatchers.Main) { openBrowser(pending.authUrl) }
                sync.completeAuth(pending, shouldCancel = { !isActive }, log = { log.info(TAG, it) })
                "Google Drive verbunden"
            } catch (e: AuthCancelledException) {
                "Google-Anmeldung abgebrochen"
            } catch (e: Exception) {
                log.warn(TAG, "Google-Anmeldung: ${e.message}")
                e.message ?: "Google-Anmeldung fehlgeschlagen"
            }
            authJob = null
            refreshDrive()
            withContext(Dispatchers.Main) { notify(message) }
        }
    }

    fun cancelConnect() {
        authJob?.cancel()
    }

    /** Trennt die Anmeldung. Die gemerkten Datei-IDs bleiben, damit ein neuer Abgleich dieselben Dateien trifft. */
    fun disconnectDrive() {
        authJob?.cancel()
        authJob = null
        store.clearToken()
        refreshDrive()
    }

    /**
     * Prüft lesend, welcher Drive-Ordner benutzt wird und welche Dateien darin liegen. Legt nichts an.
     * So lässt sich vor dem ersten Abgleich sehen, ob es derselbe Ordner wie in der Python-App ist.
     */
    fun checkFolder() {
        if (folderState.value.checking) return
        folderState.value = FolderState(checking = true)
        scope.launch(Dispatchers.IO) {
            val s = settings.settings.value
            val name = s.driveFolderName.trim().ifEmpty { DEFAULT_FOLDER }
            val id = s.driveFolderId.trim().ifEmpty { null }
            folderState.value = try {
                val check = DriveSync(store, client()).inspectFolder(name, id)
                if (!check.found) {
                    FolderState(
                        missing = id == null,
                        lines = listOf(
                            if (id != null) "Ordner mit der ID ist für diese App nicht sichtbar."
                            else "Ordner „$name“ ist für diese App nicht sichtbar.",
                            "Entweder gibt es ihn nicht, oder er wurde mit einem OAuth-Client eines anderen " +
                                "Google-Cloud-Projekts angelegt. Beim Abgleich wird kein neuer Ordner angelegt.",
                        ),
                    )
                } else {
                    val lines = ArrayList<String>()
                    lines += "Ordner „${check.name}“ gefunden" + (check.createdTime?.let { ", angelegt am ${day(it)}" } ?: "") + "."
                    if (check.sameNameCount > 1) {
                        lines += "Achtung: ${check.sameNameCount} Ordner dieses Namens sichtbar – verwendet wird der älteste. " +
                            "Für Eindeutigkeit die Ordner-ID eintragen."
                    }
                    if (check.files.isEmpty()) lines += "Der Ordner ist leer."
                    for (f in check.files) {
                        lines += "• ${f.name}" + (f.modifiedTime?.let { " – geändert ${day(it)}" } ?: "")
                    }
                    lines += "Ordner-ID: ${check.folderId}"
                    FolderState(ok = true, lines = lines)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                FolderState(lines = listOf("Prüfung fehlgeschlagen: ${e.message}"))
            }
        }
    }

    /** Legt den Ordner auf ausdrücklichen Wunsch neu an (nur nach einer Prüfung ohne Treffer angeboten). */
    fun createFolder() {
        scope.launch(Dispatchers.IO) {
            val name = settings.settings.value.driveFolderName.trim().ifEmpty { DEFAULT_FOLDER }
            folderState.value = FolderState(checking = true)
            try {
                DriveSync(store, client()).createFolder(name) { log.info(TAG, it) }
            } catch (e: Exception) {
                folderState.value = FolderState(lines = listOf("Anlegen fehlgeschlagen: ${e.message}"))
                return@launch
            }
            folderState.value = FolderState()
            checkFolder()
        }
    }

    fun cancel() {
        cancelRequested = true
        current.update { if (it.running) it.copy(status = "Wird abgebrochen …") else it }
    }

    /** Führt den Knopf aus. Ein laufender Durchgang wird nicht doppelt gestartet. */
    fun run() {
        if (job?.isActive == true) return
        val key = secrets.get(SecretStore.INTERVALS_API_KEY)
        if (key.isNullOrBlank()) {
            current.value = PostRideState(summary = "Kein Intervals.icu-API-Key hinterlegt (Einstellungen).", error = true)
            return
        }
        cancelRequested = false
        current.value = PostRideState(running = true, status = "Starte …")
        job = scope.launch(Dispatchers.IO) {
            val finished = try {
                execute(key)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // Abbruch ist kein Fehler (Befund N5)
            } catch (e: Exception) {
                log.warn(TAG, "Nach dem Training: ${IcuHttpApi.friendlyError(e)}")
                PostRideState(summary = "Fehlgeschlagen: ${IcuHttpApi.friendlyError(e)}", error = true)
            }
            current.value = finished.copy(running = false, finishedMs = System.currentTimeMillis())
            refreshDrive()
        }
    }

    private fun execute(apiKey: String): PostRideState {
        val s = settings.settings.value
        val sleep: (Long) -> Unit = { ms -> if (ms > 0) Thread.sleep(ms) }
        val api = IcuHttpApi(
            apiKey = apiKey,
            baseUrl = s.intervalsBaseUrl.trim().trimEnd('/') + "/api/v1",
            sleep = sleep,
            log = { log.info(TAG, it) },
        )
        // Wie die Vorlage mit ihren Standardwerten: Erholungsdaten an, 12 Wochen Details, Plan 14 Tage, kein JSON
        val conf = mapOf<String, Any?>("include_wellness" to true)
        val status: (Double, String) -> Unit = { fraction, text ->
            current.update { it.copy(progress = fraction.toFloat().coerceIn(0f, 1f), status = text) }
        }

        val cacheFile = File(context.filesDir, CACHE_FILE)
        val notes = ArrayList<String>()
        var cacheJson = cacheFile.takeIf { it.isFile }?.readText()
        if (runCatching { PostRideExport.needsMigration(cacheJson) }.getOrDefault(false)) {
            // vor der Umstellung auf das neue Schema eine Kopie des alten Verlaufs behalten
            val backup = File(context.filesDir, "$CACHE_FILE.pre-v2")
            if (!backup.exists()) runCatching { cacheFile.copyTo(backup) }
        }
        val export = PostRideExport(api, conf, sleep)
        val save: (String) -> Boolean = { json -> writeAtomic(cacheFile, json) }
        val result: PostRideResult = try {
            export.run(cacheJson, shouldCancel = { cancelRequested }, status = status, saveCache = save)
        } catch (e: IllegalArgumentException) {
            // Verlauf nicht lesbar: beiseitelegen und neu aufbauen statt den Knopf dauerhaft zu blockieren
            val aside = File(context.filesDir, "$CACHE_FILE.defekt")
            aside.delete()
            cacheFile.renameTo(aside)
            cacheJson = null
            notes += "Der gespeicherte Verlauf war nicht lesbar und wurde neu aufgebaut."
            log.warn(TAG, "Verlauf nicht lesbar, neu aufgebaut")
            export.run(cacheJson, shouldCancel = { cancelRequested }, status = status, saveCache = save)
        }

        // Dateien lokal ablegen (Nachweis und Rückfall, falls der Drive-Abgleich scheitert)
        val dir = File(context.filesDir, EXPORT_DIR).apply { mkdirs() }
        for (file in result.files) writeAtomic(File(dir, file.name), file.content)

        var uploaded = emptyList<String>()
        var errors = emptyList<String>()
        val c = client()
        val sync = DriveSync(store, c)
        when {
            result.files.isEmpty() -> Unit
            result.cancelled -> notes += "Abgebrochen – nichts zu Google Drive übertragen."
            c == null || !sync.isConnected() ->
                notes += "Google Drive ist nicht verbunden – die Berichte liegen nur in der App."
            else -> {
                status(0.95, "Synchronisiere mit Google Drive...")
                // Nie still einen zweiten Ordner anlegen: die Berichte müssen in denselben Ordner wie die der
                // Python-App, sonst sieht NotebookLM veraltete Dateien.
                val outcome = sync.syncFiles(
                    result.files.map { DriveFile(it.name, it.content, if (it.name.endsWith(".json")) "application/json" else "text/markdown") },
                    folderName = s.driveFolderName.trim().ifEmpty { DEFAULT_FOLDER },
                    folderId = s.driveFolderId.trim().ifEmpty { null },
                    log = { log.info(TAG, it) },
                    shouldCancel = { cancelRequested },
                    allowCreate = false,
                )
                uploaded = outcome.uploaded
                errors = outcome.errors
            }
        }
        val (summary, failed) = result.summary(uploaded, errors)
        log.info(TAG, "Nach dem Training: $summary")
        return PostRideState(
            progress = 1f,
            summary = summary,
            error = failed,
            details = notes + result.detailLines(uploaded, errors),
            quickMarkdown = result.quickMarkdown,
        )
    }

    private fun writeAtomic(target: File, text: String): Boolean = try {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("Umbenennen fehlgeschlagen")
        }
        true
    } catch (e: Exception) {
        log.warn(TAG, "Speichern fehlgeschlagen (${target.name}): ${e.message}")
        false
    }

    /** „2026-12-14T19:00:00.123Z“ → „14.12.2026 20:00“ (Ortszeit) */
    private fun day(iso: String): String = runCatching {
        java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
            .format(java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()))
    }.getOrDefault(iso)

    private companion object {
        const val DEFAULT_FOLDER = "NotebookLM_Intervals"
        const val TAG = "Export"
        const val CACHE_FILE = "intervals_history_cache.json"
        const val EXPORT_DIR = "nach_dem_training"
        const val KEY_CLIENT_JSON = "drive_client_json"
        const val FIT_SUBFOLDER = DRIVE_FIT_SUBFOLDER

        /** Von Garmin für FIT-Dateien verwendeter Typ */
        const val FIT_MIME = "application/vnd.ant.fit"
    }
}

/** Unterordner im Drive-Ordner für Diagnosepakete (Einstellungen → Diagnose). */
const val DRIVE_DIAG_SUBFOLDER = "ErgCockpit_Diagnose"

/** Unterordner im Drive-Ordner, in den die FIT-Dateien gesichert werden. */
const val DRIVE_FIT_SUBFOLDER = "ErgCockpit_FIT"
