package de.ergcockpit.export

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/** Zugriff auf die Golden-Daten aus `src/test/resources/golden` (erzeugt von `tools/make_golden.py`). */
internal object Golden {
    val now: LocalDateTime = LocalDateTime.of(2026, 12, 15, 10, 30, 0)
    val today: LocalDate = LocalDate.of(2026, 12, 15)

    private val fixtures: Obj = Dyn.obj(Dyn.parse(text("golden/fixtures.json")))!!

    /** Synthetischer Schlüssel; er darf in keiner Ausgabe erscheinen. */
    val apiKey: String = fixtures["api_key"] as String

    fun text(path: String): String =
        checkNotNull(Golden::class.java.classLoader.getResource(path)) { "Golden-Datei fehlt: $path" }
            .readText(Charsets.UTF_8)

    fun scenario(name: String): Obj = Dyn.obj(Dyn.obj(fixtures["scenarios"])!![name])!!

    fun conf(name: String): Obj = Dyn.obj(scenario(name)["conf"])!!

    @Suppress("UNCHECKED_CAST")
    fun routes(overrides: Obj): Map<String, List<Any?>> {
        val base = Dyn.obj(fixtures["routes"])!!
        val merged = LinkedHashMap<String, Any?>(base)
        merged.putAll(overrides)
        return merged.mapValues { it.value as List<Any?> }
    }

    fun expected(name: String): Obj = Dyn.obj(Dyn.parse(text("golden/$name/expected.json")))!!
}

/**
 * Spielt die Fixture-Antworten ein wie die gefälschte Python-Session: je Route eine Warteschlange,
 * bei mehr als einem Eintrag wird der erste entnommen, der letzte bleibt bestehen. Unbekannte
 * Routen werden gemerkt und mit 599 beantwortet.
 */
internal class GoldenDispatcher(routes: Map<String, List<Any?>>) : Dispatcher() {
    private val queues: Map<String, MutableList<Any?>> = routes.mapValues { it.value.toMutableList() }
    val unknownPaths: MutableList<String> = mutableListOf()

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl!!.encodedPath.removePrefix(API_PREFIX)
        val queue = queues[path]
        if (queue == null) {
            unknownPaths += path
            return MockResponse().setResponseCode(599)
        }
        val spec = Dyn.obj(if (queue.size > 1) queue.removeAt(0) else queue[0])
            ?: error("Fixture für $path ist kein Objekt")
        return spec.toResponse()
    }

    private fun Obj.toResponse(): MockResponse {
        when (this["error"]) {
            "timeout" -> return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            "connection" -> return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        }
        val status = (this["status"] as? Long)?.toInt() ?: 200
        val response = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
        (Dyn.obj(this["headers"]) ?: emptyMap()).forEach { (name, value) -> response.addHeader(name, value.toString()) }
        val body = if (containsKey("raw")) this["raw"] as String else Dyn.stringify(this["body"])
        return response.setBody(body)
    }

    companion object {
        const val API_PREFIX = "/api/v1"
    }
}

/**
 * Ein Lauf gegen den lokalen MockWebServer mit Zeitlimit 500 ms (für die Timeout-Fixtures),
 * Wartezeiten und Meldungen werden gesammelt.
 */
internal class Harness(scenario: String, extraRoutes: Obj = emptyMap()) : AutoCloseable {
    val server = MockWebServer()
    val waits: MutableList<Long> = mutableListOf()
    val logs: MutableList<String> = mutableListOf()
    val statuses: MutableList<List<Any?>> = mutableListOf()
    val saves: MutableList<String> = mutableListOf()
    val dispatcher: GoldenDispatcher
    val sleep: (Long) -> Unit = { ms -> waits += ms }
    val api: IcuHttpApi

    init {
        val overrides = LinkedHashMap<String, Any?>(Dyn.obj(Golden.scenario(scenario)["routes_override"]) ?: emptyMap())
        overrides.putAll(extraRoutes)
        dispatcher = GoldenDispatcher(Golden.routes(overrides))
        server.dispatcher = dispatcher
        server.start()
        val http = OkHttpClient.Builder().readTimeout(Duration.ofMillis(500)).retryOnConnectionFailure(false).build()
        api = IcuHttpApi(
            apiKey = Golden.apiKey,
            http = http,
            baseUrl = server.url(GoldenDispatcher.API_PREFIX).toString().trimEnd('/'),
            sleep = sleep,
            log = { logs += it },
            clock = { Golden.now },
        )
    }

    /** Alle empfangenen Anfragen in Reihenfolge: Methode, Pfad ohne Präfix, Parameter als Paare. */
    fun requests(): List<Any?> = (0 until server.requestCount).map {
        val r = server.takeRequest()
        val url = r.requestUrl!!
        val params = (0 until url.querySize).map { i -> listOf(url.queryParameterName(i), url.queryParameterValue(i)) }
        linkedMapOf<String, Any?>(
            "method" to r.method,
            "path" to url.encodedPath.removePrefix(GoldenDispatcher.API_PREFIX),
            "params" to params,
        )
    }

    override fun close() {
        server.shutdown()
    }
}
