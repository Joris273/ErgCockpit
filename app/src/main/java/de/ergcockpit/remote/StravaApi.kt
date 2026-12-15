package de.ergcockpit.remote

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException

/** Stand eines Strava-Uploads. Kennungen sind 64 Bit groß und werden deshalb als Text geführt. */
data class StravaUpload(
    val id: String,
    val status: String,
    val error: String?,
    val activityId: String?,
) {
    val finished: Boolean get() = activityId != null || error != null
}

/**
 * Strava-API mit eigener API-Anwendung (Client-ID und Secret des Nutzers).
 *
 * Tokens stehen verschlüsselt in [Secrets]; das Access-Token geht ausschließlich im
 * `Authorization`-Header hinaus und wird vor Ablauf über das Refresh-Token erneuert.
 * Die Basis-URL ist einstellbar, damit ein Wechsel der API-Adresse keinen neuen Build braucht.
 */
class StravaApi(
    private val http: HttpRunner,
    private val secrets: Secrets,
    private val baseUrl: () -> String,
    private val clientId: () -> String,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    val connected: Boolean get() = !secrets.get(KEY_REFRESH).isNullOrBlank()

    private fun base(): HttpUrl = baseUrl().trim().trimEnd('/').toHttpUrlOrNull() ?: throw IOException("ungültige Strava-Adresse")

    /** Adresse der Anmeldeseite; Strava leitet danach mit `code` auf [redirectUri] zurück. */
    fun authorizeUrl(redirectUri: String, state: String): String = base().newBuilder()
        .addPathSegments("oauth/mobile/authorize")
        .addQueryParameter("client_id", clientId().trim())
        .addQueryParameter("redirect_uri", redirectUri)
        .addQueryParameter("response_type", "code")
        .addQueryParameter("approval_prompt", "auto")
        .addQueryParameter("scope", SCOPE)
        .addQueryParameter("state", state)
        .build().toString()

    /**
     * Tauscht den Code aus der Rückleitung gegen Tokens.
     * @return Name des verbundenen Athleten
     */
    suspend fun exchangeCode(code: String, grantedScope: String?): String {
        if (grantedScope != null && "activity:write" !in grantedScope) {
            throw IOException("Strava-Freigabe ohne Upload-Recht erteilt (activity:write fehlt)")
        }
        val json = token(FormBody.Builder().add("grant_type", "authorization_code").add("code", code))
        val athlete = json.obj("athlete")
        return listOfNotNull(athlete?.text("firstname"), athlete?.text("lastname")).joinToString(" ").ifBlank { "verbunden" }
    }

    fun disconnect() {
        secrets.put(KEY_ACCESS, null)
        secrets.put(KEY_REFRESH, null)
        secrets.put(KEY_EXPIRES, null)
    }

    private suspend fun token(form: FormBody.Builder): JsonObject {
        val secret = secrets.get(KEY_CLIENT_SECRET)?.trim().takeUnless { it.isNullOrEmpty() } ?: throw IOException("kein Strava-Client-Secret hinterlegt")
        val id = clientId().trim().ifEmpty { throw IOException("keine Strava-Client-ID hinterlegt") }
        val request = Request.Builder()
            .url(base().newBuilder().addPathSegments("oauth/token").build())
            .post(form.add("client_id", id).add("client_secret", secret).build())
            .build()
        val json = lenientJson.parseToJsonElement(http.execute(request)) as? JsonObject ?: throw IOException("unerwartete Antwort auf die Token-Anfrage")
        val access = json.text("access_token") ?: throw IOException("Antwort ohne Access-Token")
        secrets.put(KEY_ACCESS, access)
        json.text("refresh_token")?.let { secrets.put(KEY_REFRESH, it) }
        secrets.put(KEY_EXPIRES, json.text("expires_at") ?: (nowSeconds() + (json.number("expires_in")?.toLong() ?: 3600L)).toString())
        return json
    }

    /** Gültiges Access-Token; wird erneuert, wenn es in weniger als fünf Minuten abläuft. */
    private suspend fun accessToken(forceRefresh: Boolean = false): String {
        val access = secrets.get(KEY_ACCESS)
        val expires = secrets.get(KEY_EXPIRES)?.toLongOrNull() ?: 0L
        if (!forceRefresh && !access.isNullOrBlank() && expires - nowSeconds() > 300) return access
        val refresh = secrets.get(KEY_REFRESH)?.takeIf { it.isNotBlank() } ?: throw IOException("nicht mit Strava verbunden")
        try {
            token(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh))
        } catch (e: ApiException) {
            if (e.code == 400 || e.code == 401) {
                disconnect()
                throw IOException("Strava-Freigabe ist nicht mehr gültig – bitte neu verbinden")
            }
            throw e
        }
        return secrets.get(KEY_ACCESS) ?: throw IOException("kein Access-Token erhalten")
    }

    private suspend fun authorized(build: (Request.Builder) -> Request.Builder): String {
        suspend fun run(force: Boolean) = http.execute(build(Request.Builder().header("Authorization", "Bearer ${accessToken(force)}")).build())
        return try {
            run(false)
        } catch (e: ApiException) {
            if (e.code != 401) throw e
            run(true)
        }
    }

    private fun api(path: String): HttpUrl = base().newBuilder().addPathSegments("api/v3/$path").build()

    /** Startet den Upload einer FIT-Datei. Die Verarbeitung läuft bei Strava asynchron weiter. */
    suspend fun upload(file: File, name: String, description: String, externalId: String, virtualRide: Boolean): StravaUpload {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody("application/octet-stream".toMediaType()))
            .addFormDataPart("data_type", "fit")
            .addFormDataPart("name", name)
            .addFormDataPart("description", description)
            .addFormDataPart("trainer", "1")
            .addFormDataPart("external_id", externalId)
            .apply { if (virtualRide) addFormDataPart("sport_type", "VirtualRide") }
            .build()
        return parseUpload(authorized { it.url(api("uploads")).post(body) })
    }

    suspend fun uploadStatus(uploadId: String): StravaUpload = parseUpload(authorized { it.url(api("uploads/$uploadId")).get() })

    /** Fragt den Upload ab, bis Strava fertig ist oder die Geduld endet (dann der letzte Stand). */
    suspend fun awaitUpload(initial: StravaUpload, polls: Int = 30, intervalMs: Long = 2000): StravaUpload {
        var current = initial
        repeat(polls) {
            if (current.finished) return current
            pause(intervalMs)
            current = uploadStatus(current.id)
        }
        return current
    }

    companion object {
        const val SCOPE = "activity:write,read"
        const val KEY_CLIENT_SECRET = "strava_client_secret"
        const val KEY_ACCESS = "strava_access_token"
        const val KEY_REFRESH = "strava_refresh_token"
        const val KEY_EXPIRES = "strava_expires_at"

        fun parseUpload(body: String): StravaUpload {
            val json = lenientJson.parseToJsonElement(body) as? JsonObject ?: throw IOException("unerwartete Antwort auf den Upload")
            return StravaUpload(
                id = json.text("id_str") ?: json.text("id") ?: throw IOException("Upload ohne Kennung beantwortet"),
                status = json.text("status").orEmpty(),
                error = json.text("error")?.takeIf { it.isNotBlank() },
                activityId = json.text("activity_id"),
            )
        }
    }
}
