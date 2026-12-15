package de.ergcockpit.drive

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.ByteString
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Offensichtlicher Testwert, kein echter Google-Client. */
internal val TEST_CLIENT = OAuthClient("test-client-id.apps.googleusercontent.com", "test-client-secret")

/** Speicher im Arbeitsspeicher für Tests. */
internal class InMemoryDriveStore(
    var token: DriveToken? = null,
    var ids: Map<String, String> = emptyMap(),
) : DriveStore {
    override fun loadToken(): DriveToken? = token
    override fun saveToken(token: DriveToken) {
        this.token = token
    }
    override fun clearToken() {
        token = null
    }
    override fun loadFileIds(): Map<String, String> = ids
    override fun saveFileIds(ids: Map<String, String>) {
        this.ids = ids.toMap()
    }
}

/** Endpunkte, die auf den MockWebServer zeigen. */
internal fun endpointsFor(server: MockWebServer) = DriveEndpoints(
    authUrl = "https://accounts.example.test/auth",
    tokenUrl = server.url("/token").toString(),
    filesUrl = server.url("/drive/v3/files").toString(),
    uploadUrl = server.url("/upload/drive/v3/files").toString(),
)

/** HTTP-Client ohne automatische Wiederholung, damit die Zählungen deterministisch sind. */
internal fun testHttp(): OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build()

/** Nächste Anfrage des Servers; schlägt nach 5 s fehl statt zu hängen. */
internal fun MockWebServer.next(): RecordedRequest =
    takeRequest(5, TimeUnit.SECONDS) ?: throw AssertionError("Keine Anfrage eingegangen")

internal fun reply(code: Int = 200, body: String = "{}"): MockResponse =
    MockResponse().setResponseCode(code).setBody(body)

/** Zerlegt einen form-urlencoded Body über den URL-Parser. */
internal fun formOf(body: String): HttpUrl = ("http://form.invalid/?" + body).toHttpUrl()

/** Ruft eine Redirect-URL auf, wie es der Browser tut; liefert Status und Seite. */
internal fun browserGet(url: String): Pair<Int, String> =
    OkHttpClient().newCall(Request.Builder().url(url).build()).execute().use { r ->
        r.code to r.body?.string().orEmpty()
    }

/** S256-Challenge zu einem Verifier (RFC 7636). */
internal fun challengeOf(verifier: String): String =
    ByteString.of(*MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        .base64Url().trimEnd('=')

/** Prüft, dass auf dem Port niemand mehr lauscht. */
internal fun isPortClosed(redirectUri: String): Boolean {
    val port = redirectUri.substringAfterLast(':').toInt()
    return try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 1000) }
        false
    } catch (e: java.net.ConnectException) {
        true
    }
}
