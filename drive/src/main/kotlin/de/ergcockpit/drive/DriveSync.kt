package de.ergcockpit.drive

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom

private const val FOLDER_MIME = "application/vnd.google-apps.folder"
private val RETRY_STATUS = setOf(429, 500, 502, 503, 504)

/** Eine hochzuladende Datei. */
data class DriveFile(val name: String, val content: String, val mimeType: String = "text/markdown")

/** Vom Drive-Server gemeldete Angaben einer Datei. */
data class DriveFileInfo(val id: String?, val webViewLink: String?)

/** Eine Datei im Zielordner, wie die Ordnerprüfung sie sieht. */
data class RemoteFile(val name: String, val modifiedTime: String?, val size: Long?)

/** Ergebnis von [DriveSync.inspectFolder]. */
data class FolderCheck(
    val found: Boolean,
    val folderId: String?,
    val name: String,
    val createdTime: String? = null,
    val link: String? = null,
    /** Wie viele sichtbare Ordner diesen Namen tragen (verwendet wird der älteste). */
    val sameNameCount: Int = 0,
    val files: List<RemoteFile> = emptyList(),
) {
    companion object {
        fun missing(name: String, id: String?) = FolderCheck(found = false, folderId = id, name = name)
    }
}

/** Der Zielordner ist nicht sichtbar, und neu anlegen war nicht erlaubt. */
class FolderMissingException(val folderName: String) : DriveException(
    "Drive-Ordner '$folderName' nicht gefunden. Es wird kein neuer angelegt – in den Einstellungen prüfen oder anlegen."
)

/** Ergebnis je Datei; bei Fehlern steht die Meldung in [error]. */
data class FileOutcome(val name: String, val ok: Boolean, val error: String? = null, val link: String? = null)

/** Ergebnis eines Sync-Laufs. Ein Fehler bei einer Datei bricht den Lauf nicht ab. */
data class SyncResult(val outcomes: List<FileOutcome>) {
    val uploaded: List<String> get() = outcomes.filter { it.ok }.map { it.name }

    /** Fehler im Format "Dateiname: Meldung" wie in der Vorlage. */
    val errors: List<String> get() = outcomes.filter { !it.ok }.map { "${it.name}: ${it.error}" }
}

/**
 * Vorübergehende Antwort, die sich mit Wartezeit wiederholen lässt: 429, 5xx und das Ratenlimit von Drive, das
 * Google als 403 mit Grund `userRateLimitExceeded`/`rateLimitExceeded` meldet.
 */
internal fun isTransient(reply: HttpReply): Boolean =
    reply.status in RETRY_STATUS || (reply.status == 403 && reply.body.contains("ratelimitexceeded", ignoreCase = true))

/** Fehler zu einer Antwort; bei einer vorübergehenden als [DriveUnreachableException], damit später neu versucht wird. */
private fun failure(message: String, reply: HttpReply): DriveException =
    if (isTransient(reply)) DriveUnreachableException(message) else DriveException(message)

/** Maskiert Apostroph und Backslash für die Drive-Suchsyntax (wie in der Vorlage). */
fun escapeQueryValue(value: String): String = value.replace("\\", "\\\\").replace("'", "\\'")

/**
 * Drive-Anbindung über direkte REST-Aufrufe (Drive API v3, Scope drive.file).
 * Speicher und OAuth-Client liefert der Aufrufer. Alle Aufrufe sind blockierend.
 */
class DriveSync(
    private val store: DriveStore,
    private val client: OAuthClient?,
    private val endpoints: DriveEndpoints = DriveEndpoints.GOOGLE,
    private val http: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val sleep: (Long) -> Unit = { ms -> Thread.sleep(ms) },
) {
    private val oauth = OAuthPkce(endpoints, http, now, sleep)
    private val random = SecureRandom()

    /** True, wenn ein Token gespeichert ist und Google es nicht abgelehnt hat. */
    fun isConnected(): Boolean {
        val token = store.loadToken() ?: return false
        if (token.refreshRejected) return false
        return !token.accessToken.isNullOrEmpty() || !token.refreshToken.isNullOrEmpty()
    }

    /** True, wenn Google die gespeicherte Anmeldung abgelehnt hat (neu verbinden). */
    fun isLoginExpired(): Boolean = store.loadToken()?.refreshRejected == true

    /** Entfernt das Token. Gemerkte Datei-IDs bleiben erhalten, wie in der Vorlage. */
    fun disconnect() = store.clearToken()

    /** Startet die Anmeldung; der Aufrufer öffnet [PendingAuthorization.authUrl] im Browser. */
    fun beginAuth(): PendingAuthorization {
        val c = client ?: throw DriveException(NO_CREDENTIALS)
        return oauth.begin(c)
    }

    /**
     * Wartet auf die Rückleitung aus dem Browser, tauscht den Code und speichert das Token.
     * Der lokale Port wird in jedem Fall geschlossen.
     */
    fun completeAuth(
        pending: PendingAuthorization,
        timeoutMs: Long = DriveTuning.AUTH_TIMEOUT_MS,
        shouldCancel: () -> Boolean = { false },
        log: (String) -> Unit = {},
    ) {
        val token = pending.awaitToken(timeoutMs, shouldCancel, log)
        store.saveToken(
            DriveToken(
                accessToken = token.accessToken,
                refreshToken = token.refreshToken,
                expiryTimeMs = now() + token.expiresInSeconds * 1000,
                refreshRejected = false,
            )
        )
        log("✓ Google Drive verbunden.")
    }

    /**
     * Findet oder erstellt den Zielordner. Eine gemerkte ID wird geprüft; neu angelegt wird nur,
     * wenn die Suche erfolgreich war und nichts fand. Mit [parentId] wird nur innerhalb dieses
     * Ordners gesucht und dort angelegt (Unterordner).
     */
    fun getOrCreateFolder(
        folderName: String = DEFAULT_FOLDER_NAME,
        log: (String) -> Unit = {},
        allowCreate: Boolean = true,
        parentId: String? = null,
    ): String {
        val idKey = folderKey(folderName, parentId)
        val known = loadIds()[idKey]
        if (!known.isNullOrEmpty()) {
            if (folderIsLive(known)) return known
            forgetId(idKey)
        }

        var query = "name = '${escapeQueryValue(folderName)}' and mimeType = '$FOLDER_MIME' and trashed = false"
        if (parentId != null) query += " and '${escapeQueryValue(parentId)}' in parents"
        val search = call("GET", searchUrl(query), null, DriveTuning.REQUEST_TIMEOUT_MS)
        if (search.status != 200) {
            throw failure("Drive-Ordnersuche fehlgeschlagen, es wird nichts neu angelegt (${shortReply(search)}).", search)
        }
        val found = searchResults(search)
        if (found.isNotEmpty()) {
            val folderId = found[0]["id"] as? String
                ?: throw DriveException("Drive-Ordnersuche: Treffer ohne ID.")
            log("Drive-Ordner '$folderName' gefunden.")
            if (found.size > 1) {
                log("Hinweis: Den Ordner '$folderName' gibt es ${found.size}× in Drive; verwendet wird der älteste.")
            }
            rememberId(idKey, folderId)
            return folderId
        }
        if (!allowCreate) throw FolderMissingException(folderName)
        return createFolder(folderName, parentId, log)
    }

    /** Legt den Ordner ausdrücklich neu an (ohne vorherige Suche) und merkt sich seine ID. */
    fun createFolder(folderName: String, parentId: String? = null, log: (String) -> Unit = {}): String {
        val idKey = folderKey(folderName, parentId)
        val meta = linkedMapOf<String, Any?>("name" to folderName, "mimeType" to FOLDER_MIME)
        if (parentId != null) meta["parents"] = listOf(parentId)
        val body = Dyn.stringify(meta).toRequestBody(JSON_MEDIA)
        val created = call("POST", filesUrl(), body, DriveTuning.REQUEST_TIMEOUT_MS)
        if (created.status == 200 || created.status == 201) {
            val folderId = parseObject(created.body)?.get("id") as? String
                ?: throw DriveException("Ordner konnte nicht erstellt werden: Antwort ohne ID.")
            log("✓ Drive-Ordner '$folderName' neu erstellt.")
            rememberId(idKey, folderId)
            return folderId
        }
        throw failure("Ordner konnte nicht erstellt werden: ${shortReply(created)}", created)
    }

    /**
     * Legt eine Datei an oder überschreibt sie (Upsert ohne Duplikate). Die gemerkte Datei-ID bleibt
     * stabil, damit verknüpfte Quellen in NotebookLM erhalten bleiben.
     */
    fun uploadOrUpdateFile(
        file: DriveFile,
        folderName: String = DEFAULT_FOLDER_NAME,
        folderId: String? = null,
        log: (String) -> Unit = {},
    ): DriveFileInfo {
        val folder = if (folderId.isNullOrBlank()) getOrCreateFolder(folderName, log) else folderId
        return upsert(file.name, file.content.toByteArray(Charsets.UTF_8), file.mimeType, folder, log)
    }

    /**
     * Legt eine Binärdatei (z. B. FIT) im Ordner [folderId] an oder überschreibt die gleichnamige –
     * wie [uploadOrUpdateFile], also ohne Duplikate bei einem erneuten Versuch.
     */
    fun uploadOrUpdateBytes(
        name: String,
        content: ByteArray,
        mimeType: String,
        folderId: String,
        log: (String) -> Unit = {},
    ): DriveFileInfo = upsert(name, content, mimeType, folderId, log)

    private fun upsert(name: String, payload: ByteArray, mimeType: String, folder: String, log: (String) -> Unit): DriveFileInfo {
        val idKey = "$folder/$name"

        val known = loadIds()[idKey]
        if (!known.isNullOrEmpty()) {
            val updated = patchContent(known, payload, mimeType)
            if (updated != null) {
                log("✓ '$name' in Drive aktualisiert.")
                return updated
            }
            forgetId(idKey)
        }

        val query = "name = '${escapeQueryValue(name)}' and '${escapeQueryValue(folder)}' in parents and trashed = false"
        val search = call("GET", searchUrl(query), null, DriveTuning.REQUEST_TIMEOUT_MS)
        if (search.status != 200) {
            throw failure(
                "'$name': Suche in Drive fehlgeschlagen, es wird keine zweite Datei angelegt (${shortReply(search)}).",
                search,
            )
        }
        val existing = searchResults(search)
        if (existing.isNotEmpty()) {
            val targetId = existing[0]["id"] as? String
                ?: throw DriveException("'$name': Treffer ohne ID.")
            if (existing.size > 1) {
                log("Hinweis: '$name' liegt ${existing.size}× im Drive-Ordner; aktualisiert wird die älteste Datei.")
            }
            val updated = patchContent(targetId, payload, mimeType)
                ?: throw DriveException("'$name' konnte nicht aktualisiert werden (Datei nicht mehr vorhanden).")
            rememberId(idKey, targetId)
            log("✓ '$name' in Drive aktualisiert.")
            return updated
        }

        // Anlegen per multipart/related: Metadaten-JSON und Inhalt in einem Request.
        val metadata = Dyn.stringify(linkedMapOf<String, Any?>("name" to name, "parents" to listOf(folder)))
        // ISO-8859-1 bildet jedes Byte auf ein Zeichen ab: so wird die Trenngrenze auch gegen Binärinhalt geprüft.
        val boundary = newBoundary(listOf(String(payload, Charsets.ISO_8859_1), metadata))
        val body = multipartRelated(boundary, metadata, mimeType, payload)
            .toRequestBody("multipart/related; boundary=$boundary".toMediaType())
        val url = uploadUrl().newBuilder().addQueryParameter("uploadType", "multipart").build()
        val created = call("POST", url, body, DriveTuning.UPLOAD_TIMEOUT_MS)
        if (created.status == 200 || created.status == 201) {
            val info = parseObject(created.body)
            val id = info?.get("id") as? String
            rememberId(idKey, id)
            log("✓ '$name' neu in Drive abgelegt.")
            return DriveFileInfo(id, info?.get("webViewLink") as? String)
        }
        throw failure("'$name' konnte nicht hochgeladen werden: ${shortReply(created)}", created)
    }

    /**
     * Lädt mehrere Dateien hoch. Der Ordner wird einmal aufgelöst; Fehler je Datei werden gesammelt.
     * [shouldCancel] wird vor jeder Datei geprüft.
     */
    fun syncFiles(
        files: List<DriveFile>,
        folderName: String = DEFAULT_FOLDER_NAME,
        folderId: String? = null,
        log: (String) -> Unit = {},
        shouldCancel: () -> Boolean = { false },
        allowCreate: Boolean = true,
    ): SyncResult {
        if (files.isEmpty()) return SyncResult(emptyList())
        val folder = if (folderId.isNullOrBlank()) {
            try {
                getOrCreateFolder(folderName, log, allowCreate)
            } catch (e: Exception) {
                return SyncResult(files.map { FileOutcome(it.name, false, error = e.message ?: "unbekannter Fehler") })
            }
        } else {
            folderId
        }

        val outcomes = mutableListOf<FileOutcome>()
        for (file in files) {
            if (shouldCancel()) {
                outcomes += FileOutcome(file.name, false, error = "Abgebrochen.")
                continue
            }
            outcomes += try {
                val info = uploadOrUpdateFile(file, folderName, folder, log)
                FileOutcome(file.name, true, link = info.webViewLink)
            } catch (e: Exception) {
                FileOutcome(file.name, false, error = e.message ?: "unbekannter Fehler")
            }
        }
        return SyncResult(outcomes)
    }

    /**
     * Prüft lesend, welcher Ordner benutzt würde und was darin liegt; legt nichts an und merkt sich nichts.
     * Mit [folderId] wird genau dieser Ordner geprüft, sonst wird nach [folderName] gesucht. Wegen des
     * Scopes `drive.file` sieht die App nur Ordner und Dateien, die mit einem OAuth-Client desselben
     * Google-Cloud-Projekts angelegt wurden.
     */
    fun inspectFolder(folderName: String = DEFAULT_FOLDER_NAME, folderId: String? = null): FolderCheck {
        val folder: Obj
        var sameName = 1
        if (!folderId.isNullOrBlank()) {
            val url = filesUrl().newBuilder()
                .addPathSegment(folderId)
                .addQueryParameter("fields", "id, name, trashed, mimeType, createdTime, webViewLink")
                .build()
            val reply = call("GET", url, null, DriveTuning.REQUEST_TIMEOUT_MS)
            if (reply.status == 404) return FolderCheck.missing(folderName, folderId)
            if (reply.status != 200) throw DriveException("Ordnerprüfung fehlgeschlagen (${shortReply(reply)}).")
            folder = parseObject(reply.body) ?: throw DriveException("Die Antwort von Drive ist ungültig.")
            if (folder["trashed"] == true || folder["mimeType"] != FOLDER_MIME) return FolderCheck.missing(folderName, folderId)
        } else {
            val query = "name = '${escapeQueryValue(folderName)}' and mimeType = '$FOLDER_MIME' and trashed = false"
            val url = searchUrl(query).newBuilder()
                .setQueryParameter("fields", "files(id, name, createdTime, webViewLink)")
                .build()
            val reply = call("GET", url, null, DriveTuning.REQUEST_TIMEOUT_MS)
            if (reply.status != 200) throw DriveException("Ordnersuche fehlgeschlagen (${shortReply(reply)}).")
            val found = searchResults(reply)
            if (found.isEmpty()) return FolderCheck.missing(folderName, null)
            folder = found[0]
            sameName = found.size
        }
        val id = folder["id"] as? String ?: throw DriveException("Ordner ohne ID.")
        val list = filesUrl().newBuilder()
            .addQueryParameter("q", "'${escapeQueryValue(id)}' in parents and trashed = false")
            .addQueryParameter("fields", "files(name, modifiedTime, size)")
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("orderBy", "name")
            .addQueryParameter("pageSize", "100")
            .build()
        val reply = call("GET", list, null, DriveTuning.REQUEST_TIMEOUT_MS)
        if (reply.status != 200) throw DriveException("Dateiliste nicht lesbar (${shortReply(reply)}).")
        val files = searchResults(reply).map {
            RemoteFile(it["name"] as? String ?: "?", it["modifiedTime"] as? String, (it["size"] as? String)?.toLongOrNull())
        }
        return FolderCheck(
            found = true,
            folderId = id,
            name = folder["name"] as? String ?: folderName,
            createdTime = folder["createdTime"] as? String,
            link = folder["webViewLink"] as? String,
            sameNameCount = sameName,
            files = files,
        )
    }

    // --- Token ---

    /** Liefert ein gültiges Access-Token und erneuert es bei Bedarf. */
    private fun accessToken(): String {
        val token = store.loadToken() ?: throw DriveException(NOT_CONNECTED)
        if (token.refreshRejected) {
            throw DriveException(
                "Die Google-Anmeldung ist abgelaufen oder wurde widerrufen. " +
                    "Bitte in den Einstellungen Google Drive neu verbinden."
            )
        }
        val access = token.accessToken.orEmpty()
        if (access.isNotEmpty() && now() < token.expiryTimeMs - DriveTuning.TOKEN_EXPIRY_MARGIN_MS) return access
        return refreshAccessToken(token)
    }

    private fun refreshAccessToken(token: DriveToken): String {
        val refresh = token.refreshToken.orEmpty()
        if (refresh.isEmpty()) throw DriveException("Die Google-Anmeldung ist abgelaufen. Bitte neu verbinden.")
        val c = client ?: throw DriveException(NO_CREDENTIALS)
        val fresh = try {
            oauth.refresh(c, refresh)
        } catch (e: RefreshRejectedException) {
            // Der Status gilt nicht mehr als verbunden; das Token bleibt bis zur Neuverbindung markiert.
            store.saveToken(token.copy(refreshRejected = true))
            throw DriveException(e.message ?: "Die Google-Anmeldung ist abgelaufen.")
        } catch (e: DriveUnreachableException) {
            throw e
        } catch (e: IOException) {
            throw DriveUnreachableException("Google nicht erreichbar, Anmeldung nicht erneuert: ${e.message}")
        } catch (e: Exception) {
            throw DriveException("Google-Anmeldung konnte nicht erneuert werden: ${e.message}")
        }
        val access = fresh.accessToken
            ?: throw DriveException("Google-Anmeldung konnte nicht erneuert werden: Antwort ohne Access-Token.")
        store.saveToken(
            token.copy(
                accessToken = access,
                expiryTimeMs = now() + fresh.expiresInSeconds * 1000,
                refreshToken = fresh.refreshToken ?: token.refreshToken,
            )
        )
        return access
    }

    // --- HTTP mit Wiederholungen ---

    /**
     * Ein Drive-Aufruf mit Bearer-Token. Bei 401 wird das Token einmal erneuert, bei 429 und 5xx
     * begrenzt wiederholt (2 s, 4 s). Netzfehler werden ebenfalls begrenzt wiederholt.
     */
    private fun call(method: String, url: HttpUrl, body: RequestBody?, timeoutMs: Long): HttpReply {
        val headerMap = LinkedHashMap<String, String>()
        headerMap["Authorization"] = "Bearer ${accessToken()}"
        val timed = timeoutClient(http, timeoutMs)
        var lastError: IOException? = null
        var refreshedOn401 = false
        for (attempt in 0 until DriveTuning.MAX_RETRIES) {
            val request = Request.Builder().url(url).method(method, body).apply {
                headerMap.forEach { (k, v) -> header(k, v) }
            }.build()
            val reply = try {
                timed.newCall(request).execute().use { r -> HttpReply(r.code, r.body?.string().orEmpty()) }
            } catch (e: IOException) {
                lastError = e
                if (attempt == DriveTuning.MAX_RETRIES - 1) break
                sleep(DriveTuning.RETRY_BASE_DELAY_MS * (attempt + 1))
                continue
            }
            if (reply.status == 401 && !refreshedOn401) {
                refreshedOn401 = true
                val token = store.loadToken() ?: throw DriveException(NOT_CONNECTED)
                headerMap["Authorization"] = "Bearer ${refreshAccessToken(token)}"
                continue
            }
            if (isTransient(reply) && attempt < DriveTuning.MAX_RETRIES - 1) {
                sleep(DriveTuning.RETRY_BASE_DELAY_MS * (attempt + 1))
                continue
            }
            return reply
        }
        throw DriveUnreachableException("Google Drive nicht erreichbar: ${lastError?.message ?: "keine Antwort"}")
    }

    /** Prüft eine gemerkte Ordner-ID (existiert und liegt nicht im Papierkorb). */
    private fun folderIsLive(folderId: String): Boolean {
        val url = filesUrl().newBuilder()
            .addPathSegment(folderId)
            .addQueryParameter("fields", "id, trashed, mimeType")
            .build()
        val reply = call("GET", url, null, DriveTuning.REQUEST_TIMEOUT_MS)
        if (reply.status != 200) return false
        val info = parseObject(reply.body) ?: return false
        return info["trashed"] != true && info["mimeType"] == FOLDER_MIME
    }

    /**
     * Überschreibt den Inhalt über die Datei-ID. Liefert null, wenn die Datei fehlt (404/410) oder
     * im Papierkorb liegt; andere Fehler werfen eine Ausnahme.
     */
    private fun patchContent(fileId: String, payload: ByteArray, mimeType: String): DriveFileInfo? {
        val url = uploadUrl().newBuilder()
            .addPathSegment(fileId)
            .addQueryParameter("uploadType", "media")
            .addQueryParameter("fields", "id, name, trashed, webViewLink")
            .build()
        val body = payload.toRequestBody(mimeType.toMediaType())
        val reply = call("PATCH", url, body, DriveTuning.UPLOAD_TIMEOUT_MS)
        if (reply.status == 404 || reply.status == 410) return null
        if (reply.status != 200) throw failure("Aktualisierung fehlgeschlagen (${shortReply(reply)}).", reply)
        val info = parseObject(reply.body) ?: emptyMap()
        if (info["trashed"] == true) return null
        return DriveFileInfo(info["id"] as? String, info["webViewLink"] as? String)
    }

    /** Antwort einer Suche. Eine unlesbare Antwort gilt als Fehler, sonst würde doppelt angelegt. */
    private fun searchResults(reply: HttpReply): List<Obj> {
        val root = parseObject(reply.body)
            ?: throw DriveException("Die Antwort von Drive ist ungültig, es wird nichts neu angelegt.")
        return Dyn.list(root["files"]).orEmpty().mapNotNull { Dyn.obj(it) }
    }

    // --- Gemerkte IDs ---

    /** Schlüssel der gemerkten Ordner-ID; ohne Elternordner wie bisher (bestehende Einträge bleiben gültig). */
    private fun folderKey(folderName: String, parentId: String?) =
        if (parentId == null) "folder:$folderName" else "folder:$parentId/$folderName"

    private fun loadIds(): MutableMap<String, String> = LinkedHashMap(store.loadFileIds())

    /** Speichert eine ID. Speicherfehler werden verschluckt, wie in der Vorlage. */
    private fun rememberId(key: String, id: String?) {
        if (id.isNullOrEmpty()) return
        val ids = loadIds()
        if (ids[key] == id) return
        ids[key] = id
        try {
            store.saveFileIds(ids)
        } catch (e: Exception) {
            // Die ID bleibt für diesen Lauf gültig; der nächste Lauf sucht erneut.
        }
    }

    private fun forgetId(key: String) {
        val ids = loadIds()
        if (ids.remove(key) == null) return
        try {
            store.saveFileIds(ids)
        } catch (e: Exception) {
            // Wie in der Vorlage: Speicherfehler nicht nach außen geben.
        }
    }

    // --- URLs und Hilfsfunktionen ---

    private fun filesUrl(): HttpUrl = endpoints.filesUrl.toHttpUrl()

    private fun uploadUrl(): HttpUrl = endpoints.uploadUrl.toHttpUrl()

    private fun searchUrl(query: String): HttpUrl = filesUrl().newBuilder()
        .addQueryParameter("q", query)
        .addQueryParameter("fields", "files(id, name, createdTime)")
        .addQueryParameter("spaces", "drive")
        .addQueryParameter("orderBy", "createdTime")
        .build()

    /** Eine zufällige Trenngrenze, die weder im Inhalt noch in den Metadaten vorkommt. */
    private fun newBoundary(avoid: List<String>): String {
        while (true) {
            val bytes = ByteArray(12)
            random.nextBytes(bytes)
            val candidate = "ergcockpit-" + bytes.joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 0xff) }
            if (avoid.none { it.contains(candidate) }) return candidate
        }
    }

    private companion object {
        val JSON_MEDIA = "application/json; charset=UTF-8".toMediaType()
    }
}

/**
 * Baut den Körper eines `multipart/related`-Uploads (Google Drive, uploadType=multipart):
 * erst das Metadaten-JSON, dann der Dateiinhalt, jeweils mit eigenem Content-Type.
 */
internal fun multipartRelated(boundary: String, metadataJson: String, mimeType: String, content: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray(Charsets.UTF_8))
    out.write(metadataJson.toByteArray(Charsets.UTF_8))
    out.write("\r\n--$boundary\r\nContent-Type: $mimeType\r\n\r\n".toByteArray(Charsets.UTF_8))
    out.write(content)
    out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
    return out.toByteArray()
}
