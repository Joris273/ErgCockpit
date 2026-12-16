package de.ergcockpit.drive

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/** Ergebnis des Token-Tauschs bzw. der Erneuerung. */
data class OAuthToken(
    val accessToken: String?,
    val refreshToken: String?,
    val expiresInSeconds: Long,
) {
    override fun toString() = "OAuthToken(accessToken=***, refreshToken=***, expiresInSeconds=$expiresInSeconds)"
}

/**
 * Google-OAuth mit Loopback-Redirect und PKCE (RFC 7636): Anmeldung über den Browser,
 * Token-Tausch und Erneuerung. Endpunkte, Uhr und Wartefunktion sind injizierbar.
 */
class OAuthPkce(
    private val endpoints: DriveEndpoints = DriveEndpoints.GOOGLE,
    private val http: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val sleep: (Long) -> Unit = { ms -> Thread.sleep(ms) },
) {
    private val random = SecureRandom()

    /** Startet den Loopback-Server und liefert Anmelde-URL und Redirect-Adresse. */
    fun begin(client: OAuthClient, scopes: List<String> = listOf(DRIVE_SCOPE)): PendingAuthorization {
        if (client.clientId.isBlank()) throw DriveException(NO_CREDENTIALS)
        val verifier = randomUrlSafe(64)
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val state = randomUrlSafe(24)
        val server = try {
            ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        } catch (e: IOException) {
            throw DriveException("Der lokale Anmeldeserver konnte nicht gestartet werden.", e)
        }
        val redirectUri = "http://127.0.0.1:${server.localPort}"
        val params = listOf(
            "client_id" to client.clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to scopes.joinToString(" "),
            "access_type" to "offline",
            "prompt" to "consent",
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "state" to state,
        )
        val query = params.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        return PendingAuthorization(this, client, verifier, state, server, redirectUri, "${endpoints.authUrl}?$query", now)
    }

    /**
     * Erneuert das Access-Token. Wirft [RefreshRejectedException], wenn Google das Refresh-Token
     * ablehnt (abgelaufen oder widerrufen); andere Fehler sind [DriveException].
     */
    fun refresh(client: OAuthClient, refreshToken: String): OAuthToken {
        val form = clientForm(client)
        form["refresh_token"] = refreshToken
        form["grant_type"] = "refresh_token"
        return postToken(form, {})
    }

    /** Tauscht den Autorisierungscode gegen Tokens; wird von [PendingAuthorization] genutzt. */
    internal fun exchange(client: OAuthClient, code: String, verifier: String, redirectUri: String, log: (String) -> Unit): OAuthToken {
        val form = clientForm(client)
        form["code"] = code
        form["grant_type"] = "authorization_code"
        form["redirect_uri"] = redirectUri
        form["code_verifier"] = verifier
        return postToken(form, log)
    }

    private fun clientForm(client: OAuthClient): LinkedHashMap<String, String> {
        val form = LinkedHashMap<String, String>()
        form["client_id"] = client.clientId
        if (client.clientSecret.isNotBlank()) form["client_secret"] = client.clientSecret
        return form
    }

    /**
     * Ruft den Token-Endpunkt auf. Netzfehler werden wiederholt (Android schränkt den Netzzugriff
     * im Hintergrund zeitweise ein); eine inhaltliche Ablehnung durch Google nicht.
     */
    private fun postToken(form: Map<String, String>, log: (String) -> Unit): OAuthToken {
        val isRefresh = form["grant_type"] == "refresh_token"
        var lastError: IOException? = null
        for (attempt in 1..DriveTuning.TOKEN_RETRY_ATTEMPTS) {
            val reply = try {
                executeForm(form)
            } catch (e: IOException) {
                lastError = e
                log("Netzwerk noch nicht bereit (Versuch $attempt/${DriveTuning.TOKEN_RETRY_ATTEMPTS})...")
                sleep(DriveTuning.TOKEN_RETRY_DELAY_MS)
                continue
            }
            if (reply.status == 200) return parseToken(reply.body)
            if (isRefresh && errorCode(reply.body) == "invalid_grant") {
                throw RefreshRejectedException(REFRESH_REJECTED_MESSAGE)
            }
            throw DriveException(describeTokenError(reply))
        }
        throw DriveUnreachableException("$NETWORK_MESSAGE\nTechnisch: ${lastError?.message}")
    }

    private fun executeForm(form: Map<String, String>): HttpReply {
        val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        val request = Request.Builder().url(endpoints.tokenUrl).post(body).build()
        return timeoutClient(http, DriveTuning.TOKEN_TIMEOUT_MS).newCall(request).execute().use { r ->
            HttpReply(r.code, r.body?.string().orEmpty())
        }
    }

    private fun parseToken(body: String): OAuthToken {
        val map = parseObject(body) ?: throw DriveException("Die Token-Antwort von Google ist ungültig.")
        val expires = (map["expires_in"] as? Number)?.toLong() ?: DriveTuning.DEFAULT_EXPIRES_IN_S
        return OAuthToken(map["access_token"] as? String, map["refresh_token"] as? String, expires)
    }

    private fun errorCode(body: String): String = parseObject(body)?.get("error")?.toString().orEmpty()

    /** Übersetzt eine Google-Fehlerantwort in einen handhabbaren Hinweis. */
    private fun describeTokenError(reply: HttpReply): String {
        val payload = parseObject(reply.body)
            ?: return "Token-Abruf fehlgeschlagen (${reply.status}): ${reply.body.take(200)}"
        val code = payload["error"]?.toString().orEmpty()
        val detail = payload["error_description"]?.toString().orEmpty()
        val hint = TOKEN_ERROR_HINTS[code]
        return if (hint != null) "$hint\n(Google: $code — $detail)"
        else "Google hat den Token-Abruf abgelehnt: $code — $detail"
    }

    private fun randomUrlSafe(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return base64Url(bytes)
    }

    private companion object {
        const val REFRESH_REJECTED_MESSAGE =
            "Die Google-Anmeldung ist abgelaufen oder wurde widerrufen. Bitte in den Einstellungen " +
                "Google Drive neu verbinden. (Steht die App in der Google Cloud Console noch auf " +
                "„Testing“, läuft die Anmeldung nach 7 Tagen ab.)"

        const val NETWORK_MESSAGE =
            "Google konnte nicht erreicht werden. Das passiert, wenn Android den Netzzugriff " +
                "kurzzeitig einschränkt, während die App im Hintergrund ist.\n" +
                "Bitte die App im Vordergrund lassen und die Anmeldung erneut starten."

        val TOKEN_ERROR_HINTS = mapOf(
            "invalid_client" to "Client-ID oder Client-Secret stimmen nicht. Bitte die Zugangsdaten erneut eintragen.",
            "invalid_grant" to "Der Anmeldecode ist abgelaufen oder wurde schon verwendet. Bitte die Anmeldung neu starten.",
            "redirect_uri_mismatch" to "Die OAuth-Client-ID erlaubt keine Loopback-Weiterleitung. Sie muss vom Typ 'Desktop-App' sein.",
        )

    }
}

/** Seite, die der Browser nach erfolgreicher Anmeldung sieht. */
private const val SUCCESS_PAGE = """<!doctype html><html lang="de"><head><meta charset="utf-8"><title>Anmeldung abgeschlossen</title></head><body style="font-family:system-ui;text-align:center;padding:3rem;background:#121318;color:#E4E6EC"><h2>Anmeldung abgeschlossen</h2><p>Sie können zur App zurückkehren und dieses Fenster schließen.</p></body></html>"""

/** Seite bei Abbruch, Fehler oder unbekannter Anfrage. */
private const val ERROR_PAGE = """<!doctype html><html lang="de"><head><meta charset="utf-8"><title>Anmeldung fehlgeschlagen</title></head><body style="font-family:system-ui;text-align:center;padding:3rem;background:#121318;color:#E4E6EC"><h2>Anmeldung fehlgeschlagen</h2><p>Bitte kehren Sie zur App zurück und versuchen Sie es erneut.</p></body></html>"""

/**
 * Ein einmalig verwendbarer Anmeldevorgang. Der Aufrufer öffnet [authUrl] im Browser und ruft danach
 * [awaitToken] auf. [close] beendet den Vorgang vorzeitig; der Port wird in jedem Fall geschlossen.
 */
class PendingAuthorization internal constructor(
    private val oauth: OAuthPkce,
    private val client: OAuthClient,
    private val verifier: String,
    private val state: String,
    private val server: ServerSocket,
    val redirectUri: String,
    val authUrl: String,
    private val now: () -> Long,
) {
    @Volatile
    private var closed = false

    /**
     * Wartet höchstens [timeoutMs] auf die Rückleitung aus dem Browser, prüft `state` und tauscht
     * den Code gegen Tokens. [shouldCancel] wird während des Wartens abgefragt.
     */
    fun awaitToken(
        timeoutMs: Long = DriveTuning.AUTH_TIMEOUT_MS,
        shouldCancel: () -> Boolean = { false },
        log: (String) -> Unit = {},
    ): OAuthToken {
        if (closed) throw DriveException("Der Anmeldevorgang ist bereits beendet. Bitte die Anmeldung neu starten.")
        try {
            val code = receiveCode(timeoutMs, shouldCancel)
            close()
            log("Anmeldung bestätigt. Tausche den Code gegen ein Token...")
            return oauth.exchange(client, code, verifier, redirectUri, log)
        } finally {
            close()
        }
    }

    /** Schließt den lokalen Server. Mehrfacher Aufruf ist unschädlich. */
    fun close() {
        if (closed) return
        closed = true
        try {
            server.close()
        } catch (e: IOException) {
            // Der Server war bereits geschlossen.
        }
    }

    private fun receiveCode(timeoutMs: Long, shouldCancel: () -> Boolean): String {
        val deadline = now() + timeoutMs
        server.soTimeout = DriveTuning.ACCEPT_POLL_MS
        val params = awaitRedirectParams(deadline, shouldCancel)
        params["error"]?.let { throw DriveException("Google hat die Anmeldung abgelehnt: $it") }
        if (params["state"] != state) {
            throw DriveException("Sicherheitsprüfung fehlgeschlagen (state stimmt nicht überein).")
        }
        return params["code"] ?: throw DriveException("Google hat keinen Autorisierungscode zurückgegeben.")
    }

    /** Nimmt Verbindungen an, bis eine Anfrage mit `code` oder `error` eintrifft. */
    private fun awaitRedirectParams(deadline: Long, shouldCancel: () -> Boolean): Map<String, String> {
        while (true) {
            if (closed || shouldCancel()) throw AuthCancelledException("Die Google-Anmeldung wurde abgebrochen.")
            if (now() >= deadline) {
                throw DriveException("Zeitüberschreitung – die Google-Anmeldung wurde nicht abgeschlossen.")
            }
            val socket = try {
                server.accept()
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                if (closed) throw AuthCancelledException("Die Google-Anmeldung wurde abgebrochen.")
                throw DriveException("Der lokale Anmeldeserver ist ausgefallen.", e)
            }
            val params = socket.use { handleBrowserRequest(it) }
            if (params != null) return params
        }
    }

    private fun handleBrowserRequest(socket: Socket): Map<String, String>? {
        val target = readRequestLine(socket)?.split(' ')?.getOrNull(1)
        val params = parseQuery(target?.substringAfter('?', "").orEmpty())
        val success = params.containsKey("code")
        val relevant = success || params.containsKey("error")
        if (relevant) {
            writeResponse(socket, 200, if (success) SUCCESS_PAGE else ERROR_PAGE)
            return params
        }
        writeResponse(socket, 404, ERROR_PAGE)
        return null
    }

    private fun readRequestLine(socket: Socket): String? = try {
        socket.soTimeout = DriveTuning.BROWSER_READ_TIMEOUT_MS
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val first = reader.readLine()
        var remaining = DriveTuning.MAX_HEADER_LINES
        while (remaining-- > 0) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        first
    } catch (e: IOException) {
        null
    }

    private fun writeResponse(socket: Socket, status: Int, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        val reason = if (status == 200) "OK" else "Not Found"
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        try {
            socket.getOutputStream().apply {
                write(head.toByteArray(Charsets.ISO_8859_1))
                write(body)
                flush()
            }
        } catch (e: IOException) {
            // Der Browser hat die Verbindung bereits geschlossen.
        }
    }
}

/** Zerlegt eine Query-Zeichenkette; leere Werte fehlen (wie parse_qs in der Vorlage). */
internal fun parseQuery(query: String): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for (pair in query.split('&')) {
        if (pair.isEmpty()) continue
        try {
            val key = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
            val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            if (value.isNotEmpty() && !result.containsKey(key)) result[key] = value
        } catch (e: IllegalArgumentException) {
            continue
        }
    }
    return result
}

private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

/** Base64url ohne Auffüllzeichen (RFC 7636). */
private fun base64Url(bytes: ByteArray): String = ByteString.of(*bytes).base64Url().trimEnd('=')
