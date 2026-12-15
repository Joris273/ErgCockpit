package de.ergcockpit.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.LocalDate

private class MapSecrets(vararg entries: Pair<String, String>) : Secrets {
    val map = HashMap(entries.toMap())
    override fun get(name: String): String? = map[name]
    override fun put(name: String, value: String?) {
        if (value == null) map.remove(name) else map[name] = value
    }
}

class RemoteApiTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val pauses = ArrayList<Long>()
    private lateinit var http: HttpRunner

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        http = HttpRunner(OkHttpClient(), attempts = 3, backoffMs = 100, io = Dispatchers.Unconfined, pause = { pauses += it })
    }

    @After
    fun tearDown() = server.shutdown()

    private fun base() = server.url("/").toString()

    private fun fitFile() = temp.newFile("fahrt.fit").apply { writeBytes(ByteArray(64) { it.toByte() }) }

    // ---------- Wiederholungen ----------

    @Test
    fun `Serverfehler und 429 werden wiederholt, inhaltliche Ablehnung nicht`() = runBlocking {
        val api = IntervalsApi(http, ::base) { "geheim" }
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("""{"id":"i1","name":"Test","sportSettings":[]}"""))
        assertEquals("i1", api.profile().athleteId)
        assertEquals(listOf(100L, 200L), pauses)
        assertEquals(3, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(403).setBody("Access denied"))
        try {
            api.profile()
            fail("403 muss als Fehler ankommen")
        } catch (e: ApiException) {
            assertEquals(403, e.code)
            assertFalse(e.retryable)
            assertTrue(e.message!!.contains("Access denied"))
        }
        assertEquals("genau ein weiterer Versuch", 4, server.requestCount)
    }

    @Test
    fun `Netzfehler werden wiederholt und am Ende gemeldet`() = runBlocking {
        val api = IntervalsApi(http, ::base) { "geheim" }
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
        try {
            api.profile()
            fail("Netzfehler muss ankommen")
        } catch (e: IOException) {
            assertFalse(e is ApiException)
        }
        assertEquals("zwei Wiederholungen", 2, pauses.size)
    }

    // ---------- Intervals.icu ----------

    @Test
    fun `Intervals - Profil mit Rad-Einstellungen, Zonen und Basic Auth`() = runBlocking {
        val api = IntervalsApi(http, ::base) { " geheim " }
        server.enqueue(
            MockResponse().setBody(
                """
                {"id":"i4711","name":"Test Athlet","icu_weight":72.4,"icu_resting_hr":48,
                 "sportSettings":[
                   {"types":["Run","TrailRun"],"ftp":350,"lthr":172,"max_hr":190,"hr_zones":[140,155,165,175,190]},
                   {"types":["Ride","VirtualRide"],"ftp":280,"indoor_ftp":270,"lthr":166,"max_hr":186,
                    "hr_zones":[132,147,155,165,170,176,186],"power_zones":[55,75,90,105,120,150,999]}
                 ]}
                """.trimIndent(),
            ),
        )
        val p = api.profile()
        assertEquals(IcuProfile("i4711", "Test Athlet", 280, 270, 166, 186, 48, 72.4, listOf(132, 147, 155, 165, 170, 176, 186), listOf(55, 75, 90, 105, 120, 150, 999)), p)
        val request = server.takeRequest()
        assertEquals("/api/v1/athlete/0", request.path)
        // "API_KEY:geheim" in Base64 – der Schlüssel wird ohne umgebende Leerzeichen gesendet
        assertEquals("Basic QVBJX0tFWTpnZWhlaW0=", request.getHeader("Authorization"))
    }

    @Test
    fun `Intervals - Sweet-Spot-Grenzen kommen aus den Rad-Einstellungen, fehlende bleiben leer`() = runBlocking {
        val api = IntervalsApi(http, ::base) { "geheim" }
        server.enqueue(
            MockResponse().setBody(
                """{"id":"i1","sportSettings":[{"types":["Ride"],"ftp":280,"sweet_spot_min":84,"sweet_spot_max":97}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"id":"i1","sportSettings":[{"types":["Ride"],"ftp":280,"sweet_spot_min":0}]}""",
            ),
        )
        val with = api.profile()
        assertEquals(84, with.sweetSpotMinPct)
        assertEquals(97, with.sweetSpotMaxPct)
        val without = api.profile()
        assertEquals(null, without.sweetSpotMinPct)
        assertEquals(null, without.sweetSpotMaxPct)
    }

    @Test
    fun `Intervals - Kalender fragt den Zeitraum aufgeloest ab und laesst andere Sportarten weg`() = runBlocking {
        val api = IntervalsApi(http, ::base) { "geheim" }
        server.enqueue(
            MockResponse().setBody(
                """[{"id":1,"type":"Ride","name":"SST"},{"id":2,"type":"Run","name":"Lauf"},{"id":3,"type":"VirtualRide","name":"VO2"},{"id":4,"name":"ohne Typ"}]""",
            ),
        )
        val events: List<JsonObject> = api.plannedWorkouts(LocalDate.of(2026, 12, 13), LocalDate.of(2026, 12, 29))
        assertEquals(listOf("SST", "VO2", "ohne Typ"), events.map { it.text("name") })
        val url = server.takeRequest().requestUrl!!
        assertEquals("/api/v1/athlete/0/events", url.encodedPath)
        assertEquals("2026-12-13", url.queryParameter("oldest"))
        assertEquals("2026-12-29", url.queryParameter("newest"))
        assertEquals("true", url.queryParameter("resolve"))
        assertEquals("WORKOUT", url.queryParameter("category"))
    }

    @Test
    fun `Intervals - Upload als Multipart mit external_id, danach DFA-Kontrolle`() = runBlocking {
        val api = IntervalsApi(http, ::base) { "geheim" }
        server.enqueue(MockResponse().setBody("""{"icu_athlete_id":"i4711","id":"i98765","activities":[{"id":"i98765"}]}"""))
        assertEquals("i98765", api.upload(fitFile(), "Grundlage 2 h", "ergcockpit-1797000000000"))
        val upload = server.takeRequest()
        assertEquals("POST", upload.method)
        assertEquals("/api/v1/athlete/0/activities", upload.requestUrl!!.encodedPath)
        assertEquals("Grundlage 2 h", upload.requestUrl!!.queryParameter("name"))
        assertEquals("ergcockpit-1797000000000", upload.requestUrl!!.queryParameter("external_id"))
        assertTrue(upload.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = upload.body.readUtf8()
        assertTrue(body.contains("name=\"file\"; filename=\"fahrt.fit\""))

        server.enqueue(MockResponse().setBody("""[{"type":"dfa_a1","data":[null,0.92,0.88]}]"""))
        assertEquals(true, api.hasDfaStream("i98765"))
        assertEquals("/api/v1/activity/i98765/streams?types=dfa_a1", server.takeRequest().path)
        server.enqueue(MockResponse().setBody("""[]"""))
        assertEquals(false, api.hasDfaStream("i98765"))
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(api.hasDfaStream("i98765"))
    }

    @Test
    fun `Intervals - ohne Schluessel geht keine Anfrage hinaus`() = runBlocking {
        val api = IntervalsApi(http, ::base) { "" }
        assertFalse(api.configured)
        try {
            api.profile()
            fail("ohne Schlüssel muss ein Fehler kommen")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("API-Key"))
        }
        assertEquals(0, server.requestCount)
    }

    // ---------- Strava ----------

    private fun strava(secrets: MapSecrets, now: Long = 1_800_000_000L) =
        StravaApi(http, secrets, ::base, { "12345" }, nowSeconds = { now }, pause = { pauses += it })

    @Test
    fun `Strava - Anmeldeadresse und Code-Tausch`() = runBlocking {
        val secrets = MapSecrets(StravaApi.KEY_CLIENT_SECRET to "s3cret")
        val api = strava(secrets)
        assertFalse(api.connected)
        val url = api.authorizeUrl("ergcockpit://localhost/strava", "abc").toHttpUrl()
        assertEquals("/oauth/mobile/authorize", url.encodedPath)
        assertEquals("12345", url.queryParameter("client_id"))
        assertEquals("ergcockpit://localhost/strava", url.queryParameter("redirect_uri"))
        assertEquals("activity:write,read", url.queryParameter("scope"))
        assertEquals("abc", url.queryParameter("state"))

        server.enqueue(
            MockResponse().setBody(
                """{"token_type":"Bearer","expires_at":1800021600,"expires_in":21600,"refresh_token":"r1","access_token":"a1","athlete":{"id":9007199254740993,"firstname":"Test","lastname":"Fahrer"}}""",
            ),
        )
        assertEquals("Test Fahrer", api.exchangeCode("code123", "read,activity:write"))
        val request = server.takeRequest()
        assertEquals("/oauth/token", request.path)
        val form = request.body.readUtf8()
        assertTrue(form.contains("grant_type=authorization_code") && form.contains("code=code123"))
        assertTrue(form.contains("client_id=12345") && form.contains("client_secret=s3cret"))
        assertEquals("a1", secrets.map[StravaApi.KEY_ACCESS])
        assertEquals("r1", secrets.map[StravaApi.KEY_REFRESH])
        assertEquals("1800021600", secrets.map[StravaApi.KEY_EXPIRES])
        assertTrue(api.connected)

        try {
            api.exchangeCode("code456", "read")
            fail("ohne activity:write darf nicht verbunden werden")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("activity:write"))
        }
    }

    @Test
    fun `Strava - abgelaufenes Token wird erneuert, Upload mit Pflichtfeldern, Polling bis zur Aktivitaet`() = runBlocking {
        val secrets = MapSecrets(
            StravaApi.KEY_CLIENT_SECRET to "s3cret",
            StravaApi.KEY_ACCESS to "alt",
            StravaApi.KEY_REFRESH to "r1",
            StravaApi.KEY_EXPIRES to "1800000100", // läuft in 100 s ab
        )
        val api = strava(secrets)
        server.enqueue(MockResponse().setBody("""{"access_token":"neu","refresh_token":"r2","expires_at":1800021600}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":16149785421,"id_str":"16149785421","external_id":"x","error":null,"status":"Your activity is still being processed.","activity_id":null}"""))
        server.enqueue(MockResponse().setBody("""{"id_str":"16149785421","error":null,"status":"Your activity is still being processed.","activity_id":null}"""))
        server.enqueue(MockResponse().setBody("""{"id_str":"16149785421","error":null,"status":"Your activity is ready.","activity_id":9223372036854775807}"""))

        val started = api.upload(fitFile(), "Grundlage", "ErgCockpit", "ergcockpit-1", virtualRide = true)
        assertEquals("16149785421", started.id)
        assertFalse(started.finished)
        val done = api.awaitUpload(started, polls = 5, intervalMs = 2000)
        assertEquals("64-Bit-Kennung bleibt exakt", "9223372036854775807", done.activityId)
        assertEquals(listOf(2000L, 2000L), pauses)

        val refresh = server.takeRequest()
        assertEquals("/oauth/token", refresh.path)
        assertTrue(refresh.body.readUtf8().contains("grant_type=refresh_token&refresh_token=r1"))
        assertEquals("r2", secrets.map[StravaApi.KEY_REFRESH])

        val upload = server.takeRequest()
        assertEquals("/api/v3/uploads", upload.path)
        assertEquals("Token nur im Header", "Bearer neu", upload.getHeader("Authorization"))
        assertFalse(upload.requestUrl!!.toString().contains("access_token"))
        val body = upload.body.readUtf8()
        for ((field, value) in listOf("data_type" to "fit", "trainer" to "1", "external_id" to "ergcockpit-1", "sport_type" to "VirtualRide", "name" to "Grundlage")) {
            val part = Regex("name=\"$field\"\\r\\n(?:Content-Length: \\d+\\r\\n)?\\r\\n${Regex.escape(value)}\\r\\n")
            assertTrue("Feld $field", part.containsMatchIn(body))
        }
        assertEquals("/api/v3/uploads/16149785421", server.takeRequest().path)
    }

    @Test
    fun `Strava - 401 erzwingt genau eine Token-Erneuerung, Fehler der Verarbeitung kommt an`() = runBlocking {
        val secrets = MapSecrets(
            StravaApi.KEY_CLIENT_SECRET to "s3cret",
            StravaApi.KEY_ACCESS to "widerrufen",
            StravaApi.KEY_REFRESH to "r1",
            StravaApi.KEY_EXPIRES to "1800020000",
        )
        val api = strava(secrets)
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Authorization Error"}"""))
        server.enqueue(MockResponse().setBody("""{"access_token":"neu","refresh_token":"r1","expires_at":1800021600}"""))
        server.enqueue(MockResponse().setBody("""{"id_str":"77","error":"fahrt.fit duplicate of activity 123","status":"There was an error processing your activity.","activity_id":null}"""))
        val status = api.uploadStatus("77")
        assertTrue(status.finished)
        assertTrue(status.error!!.contains("duplicate"))
        assertEquals(3, server.requestCount)

        // Refresh-Token ungültig: Verbindung wird gelöst, klare Meldung
        secrets.put(StravaApi.KEY_EXPIRES, "0")
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"Bad Request","errors":[{"resource":"RefreshToken","code":"invalid"}]}"""))
        try {
            api.uploadStatus("77")
            fail("ungültiges Refresh-Token muss gemeldet werden")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("neu verbinden"))
        }
        assertFalse(api.connected)
    }
}
