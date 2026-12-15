package de.ergcockpit.export

import de.ergcockpit.plan.IcuApiError
import de.ergcockpit.plan.IcuApiParsing
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration

/** Wiederholungsregeln, Fehlermeldungen und Schlüsselschutz der HTTP-Schicht. */
class IcuHttpApiTest {

    private val key = "SECRET-KEY-4711"

    /** Liefert die Antworten der Reihe nach; die letzte bleibt bestehen. */
    private class Scripted(private val replies: MutableList<MockResponse>) : Dispatcher() {
        val seen: MutableList<RecordedRequest> = mutableListOf()

        @Synchronized
        override fun dispatch(request: RecordedRequest): MockResponse {
            seen += request
            return if (replies.size > 1) replies.removeAt(0) else replies[0]
        }
    }

    private class Env(replies: MutableList<MockResponse>, apiKey: String) : AutoCloseable {
        val server = MockWebServer()
        val dispatcher = Scripted(replies)
        val waits = mutableListOf<Long>()
        val logs = mutableListOf<String>()
        val api: IcuHttpApi

        init {
            server.dispatcher = dispatcher
            server.start()
            api = IcuHttpApi(
                apiKey = apiKey,
                http = OkHttpClient.Builder().readTimeout(Duration.ofMillis(300)).retryOnConnectionFailure(false).build(),
                baseUrl = server.url("/api/v1").toString().trimEnd('/'),
                sleep = { ms -> waits += ms },
                log = { logs += it },
            )
        }

        override fun close() {
            server.shutdown()
        }
    }

    private fun status(code: Int, headers: Map<String, String> = emptyMap()): MockResponse {
        val r = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json")
        headers.forEach { (k, v) -> r.setHeader(k, v) }
        return r.setBody("null")
    }

    private fun ok(body: String): MockResponse =
        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun retryAfter_wirdUebernommenUndBegrenzt() {
        assertEquals(3L, IcuHttpApi.retryAfterSeconds("3", 0))
        assertEquals(7L, IcuHttpApi.retryAfterSeconds(" 7 ", 2))
        assertEquals(5L, IcuHttpApi.retryAfterSeconds(null, 0))
        assertEquals(10L, IcuHttpApi.retryAfterSeconds("abc", 1))
        assertEquals(1L, IcuHttpApi.retryAfterSeconds("0", 0))
        assertEquals(60L, IcuHttpApi.retryAfterSeconds("500", 0))
    }

    @Test
    fun fehlerbilder_sindVerstaendlich() {
        assertEquals("Zeitüberschreitung – Intervals.icu antwortet gerade nicht.",
            IcuHttpApi.friendlyError(SocketTimeoutException("read")))
        assertEquals("Keine Internetverbindung. Bitte Verbindung prüfen und erneut versuchen.",
            IcuHttpApi.friendlyError(IOException("boom")))
        assertEquals("Daten nicht gefunden (404).", IcuHttpApi.friendlyError(IcuApiError("Daten nicht gefunden (404).", 404)))
    }

    @Test
    fun rateLimit_wartetRetryAfterUndWiederholt() {
        Env(mutableListOf(status(429, mapOf("Retry-After" to "3")), ok("[]")), key).use { env ->
            val list = env.api.fetchActivitiesSince("i1", 7)
            assertTrue(list.isEmpty())
            assertEquals(listOf(3000L), env.waits)
            assertEquals(2, env.dispatcher.seen.size)
        }
    }

    @Test
    fun rateLimit_ohneHeader_wirdNachVersuchenAusgeschoepft() {
        Env(mutableListOf(status(429), status(429), status(429), status(429)), key).use { env ->
            try {
                env.api.fetchPlannedEvents("i1", "2026-12-15", "2026-12-16")
                fail("erwartet: IcuApiError")
            } catch (ex: IcuApiError) {
                assertEquals(IcuApiParsing.messageForStatus(429), ex.message)
                assertNull(ex.statusCode)
            }
            assertEquals(listOf(5000L, 10000L, 15000L, 20000L), env.waits)
            assertEquals(4, env.dispatcher.seen.size)
        }
    }

    @Test
    fun serverfehler_wartetZweiSekundenUndGibtNachVierVersuchenAuf() {
        Env(mutableListOf(status(500), status(500), status(500), status(500)), key).use { env ->
            try {
                env.api.fetchPlannedEvents("i1", "2026-12-15", "2026-12-16")
                fail("erwartet: IcuApiError")
            } catch (ex: IcuApiError) {
                assertEquals("Intervals.icu ist momentan nicht erreichbar (Serverfehler 500).", ex.message)
            }
            assertEquals(listOf(2000L, 2000L, 2000L), env.waits)
            assertEquals(4, env.dispatcher.seen.size)
        }
    }

    @Test
    fun serverfehler_danachErfolg_istKeinFehler() {
        Env(mutableListOf(status(500), ok("[]")), key).use { env ->
            assertTrue(env.api.fetchPlannedEvents("i1", "2026-12-15", "2026-12-16").isEmpty())
            assertEquals(listOf(2000L), env.waits)
        }
    }

    @Test
    fun netzfehler_wartenUndMeldenVerbindung() {
        val reply = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        Env(mutableListOf(reply), key).use { env ->
            try {
                env.api.fetchPlannedEvents("i1", "2026-12-15", "2026-12-16")
                fail("erwartet: IcuApiError")
            } catch (ex: IcuApiError) {
                assertEquals("Keine Internetverbindung. Bitte Verbindung prüfen und erneut versuchen.", ex.message)
            }
            assertEquals(listOf(2000L, 2000L, 2000L), env.waits)
        }
    }

    @Test
    fun clientFehler404_istSofortUndDauerhaft() {
        Env(mutableListOf(status(404)), key).use { env ->
            // Eine Kurve, die es nachweislich nicht gibt (404), ist leer, kein Fehler.
            assertTrue(env.api.fetchPowerCurveOnly("a1").isEmpty())
            assertEquals(1, env.dispatcher.seen.size)
            assertTrue(env.waits.isEmpty())
            // Andere Abrufe werfen den 404 als dauerhaft fehlend.
            try {
                env.api.fetchPlannedEvents("i1", "2026-12-15", "2026-12-16")
                fail("erwartet: IcuApiError")
            } catch (ex: IcuApiError) {
                assertEquals(404, ex.statusCode)
                assertTrue(IcuApiParsing.isPermanentAbsence(ex))
            }
            assertEquals(2, env.dispatcher.seen.size)
            assertTrue(env.waits.isEmpty())
        }
    }

    @Test
    fun unlesbareAntwort_wirdAlsFehlerGemeldet() {
        Env(mutableListOf(ok("{nicht json")), key).use { env ->
            try {
                env.api.fetchActivitiesSince("i1", 7)
                fail("erwartet: IcuApiError")
            } catch (ex: IcuApiError) {
                assertTrue(ex.message!!.startsWith("Unlesbare Antwort von Intervals.icu"))
            }
        }
    }

    @Test
    fun schluessel_erscheintNieInMeldungenOderLogs() {
        val replies = mutableListOf(status(401), status(429, mapOf("Retry-After" to "1")), ok("[]"))
        Env(replies, key).use { env ->
            assertFalse(env.api.toString().contains(key))
            try {
                env.api.buildCurrentProfile(linkedMapOf<String, Any?>())
                fail("erwartet: IcuApiError bei 401")
            } catch (ex: IcuApiError) {
                assertEquals(IcuApiParsing.messageForStatus(401), ex.message)
                assertFalse(ex.message!!.contains(key))
            }
            env.api.fetchActivitiesSince("i1", 7)
            assertFalse(env.logs.any { it.contains(key) })
            assertFalse(env.logs.any { it.contains(Credentials.basic("API_KEY", key)) })
        }
    }

    @Test
    fun anfrageTraegtBasicAuthUndUserAgent() {
        Env(mutableListOf(ok("[]")), key).use { env ->
            env.api.fetchActivitiesSince("i1", 7)
            val request = env.dispatcher.seen.single()
            assertEquals(Credentials.basic("API_KEY", key), request.getHeader("Authorization"))
            assertEquals("ErgCockpit", request.getHeader("User-Agent"))
            assertTrue(request.path!!.startsWith("/api/v1/athlete/i1/activities?oldest="))
        }
    }
}
