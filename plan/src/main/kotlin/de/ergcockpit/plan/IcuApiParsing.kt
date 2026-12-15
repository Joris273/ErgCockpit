package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import de.ergcockpit.dyn.Py
import java.time.LocalDate

/** Fehler der Intervals.icu-Schnittstelle mit HTTP-Status, falls vorhanden. */
open class IcuApiError(message: String, val statusCode: Int? = null) : Exception(message)

/**
 * Reine Auswertung von Intervals.icu-Antworten (Port der netzfreien Teile aus `intervals_api.py`).
 * Kein HTTP hier; der Abruf gehört in ein anderes Modul.
 */
object IcuApiParsing {

    const val SOURCE_API = "Intervals.icu"
    const val SOURCE_WELLNESS = "Intervals.icu Wellness"
    const val SOURCE_MANUAL = "Profileintrag"

    private val RUN_TYPES = setOf("Run", "VirtualRun", "TrailRun")
    private val RIDE_SETTING_TYPES = setOf("Ride", "VirtualRide", "GravelRide", "MountainBikeRide")
    private val ZONE_KEYS = listOf(
        "power_zones", "hr_zones", "pace_zones",
        "power_zone_names", "hr_zone_names", "pace_zone_names", "sweet_spot_pct",
    )
    private val ZONE_SOURCES = listOf(
        "power_zones" to listOf("power_zones", "powerZones", "zones"),
        "hr_zones" to listOf("hr_zones", "hrZones"),
        "pace_zones" to listOf("pace_zones", "paceZones"),
        "power_zone_names" to listOf("power_zone_names", "powerZoneNames"),
        "hr_zone_names" to listOf("hr_zone_names", "hrZoneNames"),
        "pace_zone_names" to listOf("pace_zone_names", "paceZoneNames"),
    )
    private val POWER_CURVE_DURATIONS = listOf(5L, 15L, 30L, 60L, 120L, 180L, 300L, 600L, 1200L, 1800L, 3600L)

    /** Belegt der Fehler, dass es die Daten nicht gibt (404/422)? Nur dann gilt eine Einheit als dauerhaft ohne Angabe. */
    fun isPermanentAbsence(error: Throwable?): Boolean =
        error is IcuApiError && (error.statusCode == 404 || error.statusCode == 422)

    /** Deutsche Meldung zu einem HTTP-Status (`_message_for_status`). */
    fun messageForStatus(statusCode: Int): String = when {
        statusCode == 401 -> "API-Key ungültig. Bitte in den Einstellungen prüfen."
        statusCode == 403 -> "Zugriff verweigert. Der API-Key hat keine Berechtigung für diese Daten."
        statusCode == 404 -> "Daten nicht gefunden (404)."
        statusCode == 422 -> "Intervals.icu hat die Anfrage abgelehnt (422)."
        statusCode == 429 -> "Zu viele Anfragen. Bitte einen Moment warten."
        statusCode in 500..599 -> "Intervals.icu ist momentan nicht erreichbar (Serverfehler $statusCode)."
        else -> "Unerwartete Antwort von Intervals.icu (HTTP $statusCode)."
    }

    /** `parse_pace_to_speed`: „m:ss" pro km oder Sekunden → m/s; null bei unlesbarer Angabe. */
    fun parsePaceToSpeed(paceText: Any?): Double? {
        val text = PyText.strip(PyText.strOrEmpty(paceText))
        if (text.isEmpty()) return null
        val secPerKm: Long
        if (text.contains(":")) {
            val parts = text.split(":", limit = 2)
            val minutes = PyText.parseInt(parts[0]) ?: return null
            val seconds = PyText.parseInt(parts[1]) ?: return null
            secPerKm = minutes * 60 + seconds
        } else {
            val value = PyText.parseFloat(text.replace(",", ".")) ?: return null
            if (!value.isFinite()) return null
            secPerKm = value.toLong()
        }
        return if (secPerKm > 0) 1000.0 / secPerKm else null
    }

    /** `_to_int`: Zahl aus beliebiger Eingabe (Komma zulässig), sonst [default]. */
    private fun toInt(value: Any?, default: Long?): Long? {
        val d = PyText.parseFloat(Py.str(value).replace(",", ".")) ?: return default
        return if (d.isFinite()) d.toLong() else default
    }

    /** `_to_float`: Kommazahl aus beliebiger Eingabe, sonst [default]. */
    private fun toFloat(value: Any?, default: Double?): Double? =
        PyText.parseFloat(Py.str(value).replace(",", ".")) ?: default

    /** `_positive`: Zahl, sofern sie truthy und positiv ist. */
    private fun positive(value: Any?): Double? {
        val n = toFloat(value, null) ?: return null
        return if (n != 0.0 && n > 0) n else null
    }

    /** `_int_or_none`: gerundete ganze Zahl für int/float, sonst null. */
    private fun intOrNone(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Double -> Py.round(value)
        else -> null
    }

    /** `_zone_definitions`: übernimmt die Zonenlisten aus den sportSettings, falls vorhanden. */
    private fun zoneDefinitions(sportSettings: Obj): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for ((target, candidates) in ZONE_SOURCES) {
            for (name in candidates) {
                val value = sportSettings[name]
                if (value is List<*> && value.isNotEmpty()) {
                    out[target] = value
                    break
                }
            }
        }
        return out
    }

    /** `_sweet_spot_band`: Grenzen des Sweetspot-Bandes in % der FTP. */
    private fun sweetSpotBand(sportSettings: Obj): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val low = positive(sportSettings["sweet_spot_min"])
        val high = positive(sportSettings["sweet_spot_max"])
        if (low != null && high != null && low < high) out["sweet_spot_pct"] = listOf(low, high)
        return out
    }

    /** `age_from_birthdate`: Alter in Jahren aus einem ISO-Datum; null, wenn unlesbar. */
    fun ageFromBirthdate(birthdate: Any?, today: LocalDate = LocalDate.now()): Long? {
        val born = PyText.parseIsoDate(PyText.prefix(Py.str(birthdate), 10)) ?: return null
        val beforeBirthday = today.monthValue < born.monthValue ||
            (today.monthValue == born.monthValue && today.dayOfMonth < born.dayOfMonth)
        return (today.year - born.year - if (beforeBirthday) 1 else 0).toLong()
    }

    /** Typmenge der `types`-Liste eines sportSettings-Eintrags (Python: `set(...)`). */
    private fun typesOf(raw: Any?): Set<Any?> {
        val value = PyText.or(raw, emptyList<Any?>())
        return when (value) {
            is List<*> -> value.toSet()
            is String -> value.map { it.toString() }.toSet()
            else -> emptySet()
        }
    }

    /**
     * `parse_athlete_settings`: Schwellen je Sport und Athletenwerte aus `/athlete/0`.
     * [today] wird für das Alter gebraucht (Python: `date.today()`).
     */
    fun parseAthleteSettings(athlete: Obj?, today: LocalDate = LocalDate.now()): Obj {
        val a: Obj = athlete ?: emptyMap()
        val thresholds = LinkedHashMap<String, Any?>()
        thresholds["cycling"] = LinkedHashMap<String, Any?>()
        thresholds["running"] = LinkedHashMap<String, Any?>()

        val settings = a["sportSettings"]
        if (settings is List<*>) {
            for (raw in settings) {
                val ss = Dyn.obj(raw) ?: continue
                val types = typesOf(ss["types"])
                if (types.any { it is String && it in RUN_TYPES }) {
                    val running = LinkedHashMap<String, Any?>()
                    running["ftp"] = positive(ss["ftp"])
                    running["threshold_speed"] = positive(ss["threshold_pace"])
                    running["lthr"] = positive(ss["lthr"])
                    running["max_hr"] = positive(ss["max_hr"])
                    running.putAll(zoneDefinitions(ss))
                    thresholds["running"] = running
                } else if (types.any { it is String && it in RIDE_SETTING_TYPES }) {
                    val outdoor = positive(ss["ftp"])
                    val indoor = positive(ss["indoor_ftp"])
                    val cycling = LinkedHashMap<String, Any?>()
                    cycling["ftp"] = outdoor ?: indoor
                    cycling["ftp_outdoor"] = outdoor
                    cycling["ftp_indoor"] = indoor
                    cycling["w_prime"] = positive(ss["w_prime"])
                    cycling["p_max"] = positive(ss["p_max"])
                    cycling["lthr"] = positive(ss["lthr"])
                    cycling["max_hr"] = positive(ss["max_hr"])
                    cycling.putAll(sweetSpotBand(ss))
                    cycling.putAll(zoneDefinitions(ss))
                    thresholds["cycling"] = cycling
                }
            }
        }

        val athleteValues = LinkedHashMap<String, Any?>()
        athleteValues["weight_kg"] = positive(a["icu_weight"]) ?: positive(a["weight"])
        athleteValues["age"] = ageFromBirthdate(a["icu_date_of_birth"], today)
        athleteValues["resting_hr"] = positive(a["icu_resting_hr"])

        val result = LinkedHashMap<String, Any?>()
        result["thresholds"] = thresholds
        result["athlete"] = athleteValues
        return result
    }

    /**
     * `build_profile`: sport-getrenntes Profil aus Schwellen, Körperwerten und Athletenwerten.
     * Fehlt ein Wert ganz, bleibt er leer. [conf] liefert nur noch Rückfallwerte aus den Einstellungen.
     */
    fun buildProfile(conf: Obj?, thresholds: Obj?, body: Obj?, athlete: Obj?): Obj {
        val c: Obj = conf ?: emptyMap()
        val th: Obj = thresholds ?: emptyMap()
        val b: Obj = body ?: emptyMap()
        val at: Obj = athlete ?: emptyMap()
        val cycSrc: Obj = Dyn.obj(th["cycling"]) ?: emptyMap()
        val runSrc: Obj = Dyn.obj(th["running"]) ?: emptyMap()
        val sources = LinkedHashMap<String, Any?>()

        fun pick(key: String, vararg candidates: Pair<Any?, String>): Any? {
            for ((value, source) in candidates) {
                if (Py.truthy(value)) {
                    sources[key] = source
                    return value
                }
            }
            return null
        }

        val weight = pick("weight", b["weight_kg"] to SOURCE_WELLNESS, at["weight_kg"] to SOURCE_API)
        val maxHr = pick(
            "max_hr",
            PyText.or(cycSrc["max_hr"], runSrc["max_hr"]) to SOURCE_API,
            toInt(c["max_hr"], null) to SOURCE_MANUAL,
        )
        val age = pick("age", at["age"] to SOURCE_API, toInt(c["age"], null) to SOURCE_MANUAL)
        val vo2max = pick("vo2max", b["vo2max"] to SOURCE_WELLNESS, toFloat(c["vo2max"], null) to SOURCE_MANUAL)

        val thresholdSpeed = runSrc["threshold_speed"]
        val runFtp = runSrc["ftp"]

        fun zones(source: Obj): LinkedHashMap<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            for (k in ZONE_KEYS) if (Py.truthy(source[k])) out[k] = source[k]
            return out
        }

        val common = LinkedHashMap<String, Any?>()
        common["weight_kg"] = weight
        common["max_hr"] = intOrNone(maxHr)
        common["age"] = intOrNone(age)

        val cycling = LinkedHashMap<String, Any?>()
        cycling["ftp"] = intOrNone(cycSrc["ftp"])
        cycling["ftp_outdoor"] = intOrNone(cycSrc["ftp_outdoor"])
        cycling["ftp_indoor"] = intOrNone(cycSrc["ftp_indoor"])
        cycling["w_prime"] = intOrNone(cycSrc["w_prime"])
        cycling["p_max"] = intOrNone(cycSrc["p_max"])
        cycling["vo2max"] = vo2max
        cycling["lthr"] = intOrNone(cycSrc["lthr"])
        cycling.putAll(common)
        cycling.putAll(zones(cycSrc))

        val running = LinkedHashMap<String, Any?>()
        running["run_ftp"] = intOrNone(runFtp)
        running["threshold_speed"] = thresholdSpeed
        running["threshold_pace_sec_per_km"] = PlanAnalysis.speedToPace(thresholdSpeed)
        running["lthr"] = intOrNone(runSrc["lthr"])
        running.putAll(common)
        running.putAll(zones(runSrc))

        val bodyOut = LinkedHashMap<String, Any?>()
        for ((k, v) in b) if (v != null) bodyOut[k] = v

        val result = LinkedHashMap<String, Any?>()
        result["cycling"] = cycling
        result["running"] = running
        result["body"] = bodyOut
        result["sources"] = sources
        return result
    }

    /** Bestwerte-Dauern in Sekunden, für die eine Kurve ausgewiesen wird. */
    private fun fmtDuration(secs: Long): String = if (secs < 60) "${secs}s" else "${secs / 60}min"

    /** Schlüssel für die Zuordnung Sekunde → Wert: Zahlen gleichen sich über ihren Zahlenwert. */
    private fun lookupKey(v: Any?): Any? = when (v) {
        is Boolean -> if (v) 1.0 else 0.0
        is Number -> v.toDouble()
        is String, null -> v
        else -> null
    }

    /** `int(val)` aus Python für die Kurvenwerte. Wirft bei unzulässigen Werten (wie Python). */
    private fun pyIntOf(v: Any?): Long = when (v) {
        is Long -> v
        is Int -> v.toLong()
        is Double -> if (v.isFinite()) v.toLong() else throw IllegalArgumentException("cannot convert float")
        is Boolean -> if (v) 1L else 0L
        is String -> PyText.parseInt(v) ?: throw IllegalArgumentException("invalid literal for int()")
        else -> throw IllegalArgumentException("int() argument")
    }

    /**
     * `power_curve_from_response`: Antwort von `/activity/{id}/power-curve` → `{"5s": 900, ...}`.
     * Nicht hashbare Schlüssel werden übergangen (Python bricht dort ab).
     */
    fun powerCurveFromResponse(pc: Any?): Obj {
        val obj = Dyn.obj(pc) ?: return LinkedHashMap()
        val secs = obj["secs"]
        val watts = obj["watts"]
        if (secs !is List<*> || watts !is List<*>) return LinkedHashMap()

        val lookup = HashMap<Any?, Any?>()
        for (i in 0 until minOf(secs.size, watts.size)) {
            val item = secs[i]
            if (item is Map<*, *> || item is List<*>) continue
            lookup[lookupKey(item)] = watts[i]
        }

        val out = LinkedHashMap<String, Any?>()
        for (d in POWER_CURVE_DURATIONS) {
            val v = lookup[d.toDouble()] ?: continue
            out[fmtDuration(d)] = pyIntOf(v)
        }
        return out
    }
}
