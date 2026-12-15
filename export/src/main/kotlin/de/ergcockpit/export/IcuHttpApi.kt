package de.ergcockpit.export

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import de.ergcockpit.dyn.Py
import de.ergcockpit.plan.IcuApiError
import de.ergcockpit.plan.IcuApiParsing
import de.ergcockpit.plan.IcuApiPort
import de.ergcockpit.report.Analysis
import de.ergcockpit.report.DEEP_DONE_FLAG
import de.ergcockpit.report.DEEP_MISSING_FLAG
import de.ergcockpit.report.HRV_STREAM_REQUEST
import de.ergcockpit.report.VALID_ACTIVITY_TYPES
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.Duration

/** Profil-Ergebnis von [IcuHttpApi.buildCurrentProfile]: Athleten-ID und das sportgetrennte Profil. */
data class CurrentProfile(val athleteId: String, val profile: Obj)

/**
 * HTTP-Schicht der Intervals.icu-Schnittstelle (Port der Abrufe aus `intervals_api.py`).
 *
 * - Authentifizierung: HTTP Basic, Benutzer `API_KEY`, Passwort = Schlüssel. Der Schlüssel
 *   erscheint in keiner Log-, Fehler- oder `toString`-Ausgabe.
 * - Wiederholungen wie in Python: bis zu 4 Versuche; 429 wartet `Retry-After` (1–60 s, sonst
 *   (Versuch+1)·5 s); 5xx und Netzfehler warten 2 s; 4xx außer 429 brechen sofort ab.
 * - [sleep] erhält Millisekunden, [log] nur Meldungen ohne Schlüssel.
 * - [clock] liefert „jetzt" für die Abrufzeiträume (Python: `datetime.now()`).
 */
class IcuHttpApi(
    apiKey: String,
    private val http: OkHttpClient = defaultHttpClient(),
    private val baseUrl: String = "https://intervals.icu/api/v1",
    private val sleep: (Long) -> Unit = { ms -> if (ms > 0) Thread.sleep(ms) },
    private val log: (String) -> Unit = {},
    private val clock: () -> LocalDateTime = { LocalDateTime.now() },
) : IcuApiPort {

    private val authorization: String = Credentials.basic("API_KEY", apiKey.trim())

    override var wellnessError: String? = null
        private set

    private var cachedAthlete: AthleteInfo? = null

    /** Athletendaten aus `/athlete/0`, wie sie `get_athlete_profile` zwischenspeichert. */
    private class AthleteInfo(val athleteId: String, val thresholds: Obj, val athlete: Obj)

    /** Interner Ausgang eines einzelnen HTTP-Versuchs. */
    private sealed class Reply {
        class Ok(val body: String) : Reply()
        class RateLimited(val waitSec: Long) : Reply()
        class ServerError(val status: Int) : Reply()
    }

    /** Stellt einen HTTP-Status ≥ 500 dar (Python: `raise_for_status`). */
    private class HttpFailure(val status: Int) : Exception(IcuApiParsing.messageForStatus(status))

    override fun toString(): String = "IcuHttpApi(apiKey=<verborgen>, baseUrl=$baseUrl)"

    // =====================================================================
    // Profil
    // =====================================================================

    /**
     * Profil für einen Export (Python: `build_current_profile`). Holt Athletendaten **neu**,
     * danach die Körperwerte aus der Wellness der letzten 90 Tage, und baut das Profil.
     */
    fun buildCurrentProfile(conf: Obj): CurrentProfile {
        val athlete = fetchAthleteProfile()
        val body = fetchBodyMetrics(athlete.athleteId)
        val profile = IcuApiParsing.buildProfile(conf, athlete.thresholds, body, athlete.athlete)
        return CurrentProfile(athlete.athleteId, profile)
    }

    private fun fetchAthleteProfile(): AthleteInfo {
        val data = getWithRetry("/athlete/0")
        val obj = Dyn.obj(data)
        if (obj == null || !Py.truthy(obj["id"])) {
            throw IcuApiError("Athleten-Daten konnten nicht abgerufen werden.")
        }
        val parsed = IcuApiParsing.parseAthleteSettings(obj, today())
        val info = AthleteInfo(
            athleteId = Py.str(obj["id"]),
            thresholds = Dyn.obj(parsed["thresholds"]) ?: emptyMap(),
            athlete = Dyn.obj(parsed["athlete"]) ?: emptyMap(),
        )
        cachedAthlete = info
        return info
    }

    private fun fetchBodyMetrics(athleteId: String): Obj {
        val today = today()
        val wellness = fetchWellnessMap(
            athleteId,
            today.minusDays(BODY_METRICS_DAYS.toLong()).toString(),
            today.toString(),
        )
        return Analysis.summarizeBodyMetrics(wellness, today)
    }

    // =====================================================================
    // Abrufe (Port von intervals_api.py)
    // =====================================================================

    /** Alle relevanten Einheiten (Rad, Lauf, Indoor) der letzten [daysBack] Tage. */
    override fun fetchActivitiesSince(athleteId: String, daysBack: Int): List<Any?> {
        val oldest = clock().minusDays(daysBack.toLong()).format(DATE_TIME_FORMAT)
        val data = getWithRetry("/athlete/$athleteId/activities", listOf("oldest" to oldest))
        val list = Dyn.list(data) ?: return emptyList()
        return list.filter { item ->
            val type = Dyn.obj(item)?.get("type") as? String
            type != null && type in VALID_ACTIVITY_TYPES
        }
    }

    /** Tag (ISO) → verdichtete Wellness-Werte. Ein Fehler wird in [wellnessError] festgehalten. */
    override fun fetchWellnessMap(athleteId: String, oldestDate: String, newestDate: String): Obj {
        wellnessError = null
        val records = try {
            getWithRetry("/athlete/$athleteId/wellness", listOf("oldest" to oldestDate, "newest" to newestDate))
        } catch (ex: Exception) {
            wellnessError = friendlyError(ex)
            log("Wellness-Abruf übersprungen: $wellnessError")
            return LinkedHashMap()
        }
        val list = Dyn.list(records) ?: return LinkedHashMap()
        val out = LinkedHashMap<String, Any?>()
        for (item in list) {
            val rec = Dyn.obj(item) ?: continue
            val date = rec["id"]
            if (!Py.truthy(date)) continue
            val compact = Analysis.extractWellness(rec)
            if (compact.isNotEmpty()) out[Py.str(date)] = compact
        }
        return out
    }

    /** Kalendereinträge mit aufgelösten Prozentzielen (`resolve=true`). Fehler werden geworfen. */
    override fun fetchPlannedEvents(
        athleteId: String,
        oldestDate: String,
        newestDate: String,
        logCb: ((String) -> Unit)?,
    ): List<Any?> {
        val data = getWithRetry(
            "/athlete/$athleteId/events",
            listOf("oldest" to oldestDate, "newest" to newestDate, "resolve" to "true"),
            logCb ?: log,
        )
        return Dyn.list(data) ?: emptyList()
    }

    /**
     * Vollständige Verarbeitung einer Einheit (Python: `process_single_activity`): Details,
     * Intervalle, bei [doDeep] Streams-Auswertung. Ohne Tiefe nur die Bestwerte-Kurve.
     */
    override fun processSingleActivity(act: Obj, wellnessMap: Obj, doDeep: Boolean, profile: Obj?): Obj {
        val actId = act["id"]
        val idStr = Py.str(actId)
        val details = getWithRetry("/activity/$idStr")
        val intervalsRes = getWithRetry("/activity/$idStr/intervals")

        val rawIntervals: List<Any?>? = when (intervalsRes) {
            is Map<*, *> -> if (intervalsRes.containsKey("icu_intervals")) {
                intervalsRes["icu_intervals"] as? List<Any?>
            } else {
                emptyList()
            }
            is List<*> -> intervalsRes as List<Any?>
            else -> emptyList()
        }

        val sport = Analysis.sportOf(act["type"])
        var deepAnalysis: Obj? = null
        var deepMissing = false
        if (doDeep) {
            val merged = LinkedHashMap<String, Any?>(act)
            Dyn.obj(details)?.let { merged.putAll(it) }
            val ftp = Analysis.activityFtp(merged, profile) ?: 0L
            val thresholdSpeed = if (sport == "running") {
                val running = Dyn.obj(Dyn.obj(profile)?.get("running"))
                Py.num(running?.get("threshold_speed"))
            } else {
                null
            }
            deepAnalysis = try {
                analyzeStreams(idStr, ftp.toDouble(), sport, thresholdSpeed)
            } catch (ex: Exception) {
                deepMissing = true
                null
            }
        } else if (sport != "running") {
            val curve = try {
                fetchPowerCurveOnly(actId)
            } catch (ex: Exception) {
                emptyMap()
            }
            if (curve.isNotEmpty()) deepAnalysis = linkedMapOf("power_curve" to curve)
        }

        val dateKey = Py.str(if (act.containsKey("start_date_local")) act["start_date_local"] else "").take(10)
        val wellnessForDate = if (wellnessMap.isNotEmpty()) Dyn.obj(wellnessMap[dateKey]) else null

        val mergedForHrv = LinkedHashMap<String, Any?>(act)
        Dyn.obj(details)?.let { mergedForHrv.putAll(it) }
        val hrvSummary = fetchHrvSummary(idStr, mergedForHrv)
        val result = Analysis.extractMetrics(
            act,
            Dyn.obj(details) ?: emptyMap(),
            rawIntervals,
            wellnessForDate,
            deepAnalysis,
            null,
            hrvSummary,
        )
        if (deepMissing) {
            result[DEEP_MISSING_FLAG] = true
        } else if (doDeep) {
            result[DEEP_DONE_FLAG] = true
        }
        return result
    }

    /**
     * DFA α1 und Atemfrequenz (Python: `fetch_hrv_summary`): ein Zusatzabruf nur, wenn `stream_types`
     * sie ausweist. Zusatzwerte: Fehler ergeben eine leere Zusammenfassung, die Einheit bleibt vollständig.
     */
    private fun fetchHrvSummary(actId: String, activity: Map<String, Any?>): Map<String, Any?> {
        if (!Analysis.wantsHrvStreams(activity)) return emptyMap()
        val streams = try {
            getWithRetry("/activity/$actId/streams", listOf("types" to HRV_STREAM_REQUEST))
        } catch (ex: Exception) {
            if (!IcuApiParsing.isPermanentAbsence(ex)) log("HRV-Streams für $actId nicht abrufbar: ${friendlyError(ex)}")
            return emptyMap()
        }
        return Analysis.summarizeHrvStreams(streams)
    }

    /** Bestwerte-Kurve einer Einheit; leer, wenn die API nachweislich keine hat (404/422). */
    override fun fetchPowerCurveOnly(actId: Any?): Obj {
        val pc = try {
            getWithRetry("/activity/${Py.str(actId)}/power-curve")
        } catch (ex: Exception) {
            if (IcuApiParsing.isPermanentAbsence(ex)) return LinkedHashMap()
            throw ex
        }
        return Analysis.powerCurveFromResponse(pc)
    }

    /**
     * Kennzahlen aus den Streams (Python: `_analyze_streams`). `null`, wenn es nachweislich keine
     * Streams gibt (404/422) oder keine auswertbaren. Vorübergehende Fehler werden geworfen.
     */
    private fun analyzeStreams(actId: String, ftp: Double, sport: String, thresholdSpeed: Double?): Obj? {
        val types = if (sport == "running") "watts,heartrate,cadence,time,velocity_smooth" else "watts,heartrate,cadence,time"
        val streams = try {
            getWithRetry("/activity/$actId/streams", listOf("types" to types))
        } catch (ex: Exception) {
            if (IcuApiParsing.isPermanentAbsence(ex)) return null
            log("Stream-Abruf für $actId fehlgeschlagen: ${friendlyError(ex)}")
            throw ex
        }
        val list = Dyn.list(streams) ?: return null

        val streamMap = LinkedHashMap<String, Any?>()
        for (item in list) {
            val s = Dyn.obj(item) ?: continue
            val type = s["type"] as? String ?: continue
            streamMap[type] = s["data"]
        }
        val watts = streamMap["watts"] as? List<Any?>
        val hr = streamMap["heartrate"] as? List<Any?>
        val cadence = streamMap["cadence"] as? List<Any?>
        val speed = streamMap["velocity_smooth"] as? List<Any?>

        if (watts != null && watts.isNotEmpty()) {
            val result = LinkedHashMap<String, Any?>()
            val fetched = try {
                fetchPowerCurveOnly(actId)
            } catch (ex: Exception) {
                emptyMap()
            }
            // Die Streams liegen bereits vor: daraus ist die Kurve genauso gut.
            val powerCurve = if (fetched.isNotEmpty()) fetched else Analysis.computePowerCurve(watts)
            if (powerCurve.isNotEmpty()) result["power_curve"] = powerCurve
            result["detected_efforts"] = Analysis.detectEfforts(watts, hr, ftp, cadence)
            result["power_timeseries"] = Analysis.downsampleSeries(watts, hr)
            result["power_distribution"] = Analysis.powerHistogram(watts)
            val coasting = Analysis.computeCoastingStats(watts)
            if (coasting != null && coasting.isNotEmpty()) result["coasting_stats"] = coasting
            val pacing = Analysis.computePacingSegments(watts, hr, cadence)
            if (pacing.isNotEmpty()) result["pacing_segments"] = pacing
            if (sport == "running" && speed != null && speed.isNotEmpty()) {
                val paceCurve = Analysis.computePaceCurve(speed)
                if (paceCurve.isNotEmpty()) result["pace_curve"] = paceCurve
                result["pace_distribution"] = Analysis.paceHistogram(speed)
            }
            return result
        }

        if (sport == "running" && speed != null && speed.isNotEmpty()) {
            val result = LinkedHashMap<String, Any?>()
            result["analysis_basis"] = "pace"
            val paceCurve = Analysis.computePaceCurve(speed)
            if (paceCurve.isNotEmpty()) result["pace_curve"] = paceCurve
            result["detected_efforts"] = Analysis.detectPaceEfforts(speed, hr, thresholdSpeed)
            result["pace_timeseries"] = Analysis.downsamplePaceSeries(speed, hr)
            result["pace_distribution"] = Analysis.paceHistogram(speed)
            return result
        }
        return null
    }

    // =====================================================================
    // Netzwerk
    // =====================================================================

    /**
     * Ein GET mit den Wiederholungsregeln aus `fetch_with_retry`. Liefert den geparsten JSON-Wert.
     * Fehler: [IcuApiError] (4xx sofort; nach Ausschöpfen der Versuche ohne HTTP-Status).
     */
    private fun getWithRetry(
        path: String,
        params: List<Pair<String, String>> = emptyList(),
        logCb: (String) -> Unit = log,
    ): Any? {
        var lastError: Throwable? = null
        for (attempt in 0 until MAX_RETRIES) {
            try {
                when (val reply = execute(path, params, attempt)) {
                    is Reply.Ok -> return parseBody(reply.body)
                    is Reply.RateLimited -> {
                        logCb("Rate-Limit erreicht. Warte ${reply.waitSec}s...")
                        sleep(reply.waitSec * 1000L)
                        lastError = IcuApiError(IcuApiParsing.messageForStatus(429), 429)
                    }
                    is Reply.ServerError -> {
                        lastError = HttpFailure(reply.status)
                        if (attempt == MAX_RETRIES - 1) break
                        sleep(RETRY_DELAY_MS)
                    }
                }
            } catch (ex: IOException) {
                lastError = ex
                if (attempt == MAX_RETRIES - 1) break
                sleep(RETRY_DELAY_MS)
            }
        }
        throw IcuApiError(lastError?.let { friendlyError(it) } ?: "Intervals.icu antwortet nicht.")
    }

    private fun execute(path: String, params: List<Pair<String, String>>, attempt: Int): Reply {
        val builder = "${baseUrl.trimEnd('/')}$path".toHttpUrl().newBuilder()
        for ((name, value) in params) builder.addQueryParameter(name, value)
        val request = Request.Builder()
            .url(builder.build())
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()
        return http.newCall(request).execute().use { res ->
            val code = res.code
            when {
                code == 429 -> Reply.RateLimited(retryAfterSeconds(res.header("Retry-After"), attempt))
                code in 400..499 -> throw IcuApiError(IcuApiParsing.messageForStatus(code), code)
                code >= 500 -> Reply.ServerError(code)
                else -> Reply.Ok(res.body?.string() ?: "")
            }
        }
    }

    private fun parseBody(body: String): Any? = try {
        Dyn.parse(body)
    } catch (ex: Exception) {
        throw IcuApiError("Unlesbare Antwort von Intervals.icu: ${ex.message ?: "ungültiges JSON"}")
    }

    private fun today(): LocalDate = clock().toLocalDate()

    companion object {
        /** Versuche je Abruf (Python: `max_retries=4`). */
        const val MAX_RETRIES = 4

        /** Wartezeit nach Netzfehler und 5xx in Millisekunden. */
        const val RETRY_DELAY_MS = 2000L

        /** Rückblick der Körperwerte in Tagen. */
        const val BODY_METRICS_DAYS = 90

        /** Kennung für Intervals.icu; ohne User-Agent antwortet die API mit 403. */
        const val USER_AGENT = "ErgCockpit"

        private val DATE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'00:00:00")

        /**
         * Zeitlimit 15 s je Anfrage (Python: `REQUEST_TIMEOUT`). Ohne automatische Wiederholung der
         * Verbindung, damit nur [MAX_RETRIES] Versuche stattfinden (wie bei `requests`).
         */
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(15))
            .readTimeout(Duration.ofSeconds(15))
            .writeTimeout(Duration.ofSeconds(15))
            .retryOnConnectionFailure(false)
            .build()

        /** Wartezeit bei 429: `Retry-After` in 1–60 s, sonst (Versuch+1)·5 s (Python: `_retry_after_seconds`). */
        fun retryAfterSeconds(header: String?, attempt: Int): Long {
            val default = (attempt + 1) * 5L
            val value = header?.trim()?.toLongOrNull() ?: return default
            return maxOf(1L, minOf(60L, value))
        }

        /** Verständliche Meldung zu einem Fehler (Python: `friendly_error`). Enthält nie den Schlüssel. */
        fun friendlyError(error: Throwable): String = when (error) {
            is IcuApiError -> error.message ?: "Fehler"
            is HttpFailure -> IcuApiParsing.messageForStatus(error.status)
            is SocketTimeoutException -> "Zeitüberschreitung – Intervals.icu antwortet gerade nicht."
            is IOException -> "Keine Internetverbindung. Bitte Verbindung prüfen und erneut versuchen."
            else -> error.message ?: error.javaClass.simpleName
        }
    }
}
