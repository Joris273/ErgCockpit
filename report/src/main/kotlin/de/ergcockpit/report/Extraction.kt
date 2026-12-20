package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// Extraktion und Bereinigung (intervals_analysis.py: extract_wellness, zone_label, activity_ftp,
// activity_weight, summarize_body_metrics, extract_metrics, prune_empty_and_nulls,
// filter_work_intervals, optimize_activity_for_history, build_final_json).
//
// Schlüssel-Konvention: Aktivität = LinkedHashMap mit den Python-Schlüsseln.
// Python-Tupel (Zonengrenzen) werden als [ZoneBound] geführt und erst in build_final_json
// zu Listen [untere, obere, Name] gewandelt, so wie sie JSON ausgeben würde.

/** Python `x or {}` für Maps: Nicht-Dict und None werden zum leeren Dict. */
internal fun asMap(v: Any?): Map<String, Any?> = Dyn.obj(v) ?: emptyMap()

private val ISO_DAY: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

/** Reduziert einen Wellness-Tages-Record auf die gefüllten, für die KI relevanten Felder. */
fun extractWellness(rec: Map<String, Any?>): LinkedHashMap<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    fun put(key: String, value: Any?) {
        if (value != null) out[key] = value
    }

    val sleepSecs = RPy.safeInt(rec["sleepSecs"])
    put("sleep_hours", if (sleepSecs != null && sleepSecs >= 0) RPy.round(sleepSecs / 3600.0, 2) else null)
    put("sleep_score", RPy.safeInt(rec["sleepScore"]))
    put("sleep_quality", RPy.safeInt(rec["sleepQuality"]))
    put("avg_sleeping_hr", RPy.safeInt(rec["avgSleepingHR"]))
    put("resting_hr", RPy.safeInt(rec["restingHR"]))
    put("hrv", RPy.safeFloat(rec["hrv"]))
    put("hrv_sdnn", RPy.safeFloat(rec["hrvSDNN"]))
    put("spO2", RPy.safeFloat(rec["spO2"]))
    put("vo2max", RPy.safeFloat(rec["vo2max"]))
    put("stress", RPy.safeFloat(rec["stress"]))
    put("readiness", RPy.safeFloat(rec["readiness"]))
    put("steps", RPy.safeInt(rec["steps"]))
    put("weight_kg", RPy.safeFloat(rec["weight"]))
    // Körperfett misst nur die Waage. Der Sync füllt Tage ohne Wiegen mit dem letzten
    // Gewicht auf, nicht aber das Körperfett — es markiert damit die tatsächlich gewogenen Tage.
    put("body_fat_pct", RPy.safeFloat(rec["bodyFat"]))
    put("soreness", RPy.safeInt(rec["soreness"]))
    put("fatigue", RPy.safeInt(rec["fatigue"]))
    put("mood", RPy.safeInt(rec["mood"]))
    put("motivation", RPy.safeInt(rec["motivation"]))
    put("injury", RPy.safeInt(rec["injury"]))

    val ctl = RPy.safeFloat(rec["ctl"])
    val atl = RPy.safeFloat(rec["atl"])
    put("ctl_fitness", ctl?.let { RPy.round(it, 1) })
    put("atl_fatigue", atl?.let { RPy.round(it, 1) })
    if (ctl != null && atl != null) out["form_tsb"] = RPy.round(ctl - atl, 1)
    put("ramp_rate", RPy.safeFloat(rec["rampRate"]))

    // Subjektive Notizen im Wellness-Tageslog
    val comments = Py.str(pyOr(rec["comments"], "")).trim()
    if (comments.isNotEmpty()) out["comments"] = comments
    return out
}

/** Zonen-Kennung samt Name aus der API („Z4 Threshold“). */
fun zoneLabel(bounds: Map<String, ZoneBound>?, zoneId: String): String {
    val name = bounds?.get(zoneId)?.name
    return if (!name.isNullOrEmpty()) "$zoneId $name" else zoneId
}

/** Rolle/virtuelle Fahrt? Maßgeblich ist `trainer`, sonst der Aktivitätstyp. */
internal fun isIndoor(act: Map<String, Any?>): Boolean {
    val sm = asMap(act["session_metrics"])
    val trainer = if (sm["trainer"] != null) sm["trainer"] else act["trainer"]
    val type = act["type"]
    return trainer == true || (type is String && (type == "VirtualRide" || type == "VirtualRun"))
}

/**
 * Näherung des Ø-Drehmoments aus Ø Leistung und Ø Trittfrequenz: M = P / (2π · n / 60) (Python `derived_torque`).
 * `null` ohne gültige, positive Werte.
 */
fun derivedTorque(avgPower: Any?, avgCadence: Any?): Double? {
    val p = Py.num(avgPower) ?: return null
    val n = Py.num(avgCadence) ?: return null
    if (p <= 0 || n <= 0) return null
    return Py.round(p * 60 / (2 * Math.PI * n), 1)
}

/** Mechanische Arbeit in kJ (kaufmännisch gerundet) aus `icu_joules` (Python `work_kj`); `null` ohne positiven Wert. */
fun workKj(joules: Any?): Long? {
    val j = RPy.safeFloat(joules) ?: return null
    if (j <= 0) return null
    return (j / 1000.0 + 0.5).toLong()
}

/** „Ø / Max“ der Herzfrequenz für Übersichtstabellen (Python `_fmt_hr_pair`). */
internal fun fmtHrPair(sm: Map<String, Any?>): String {
    val avg = sm["avg_hr"]
    val max = sm["max_hr"]
    if (!Py.truthy(avg) && !Py.truthy(max)) return "-"
    return "${if (Py.truthy(avg)) Py.str(avg) else "-"} / ${if (Py.truthy(max)) Py.str(max) else "-"}"
}

/** Ø Trittfrequenz und Ø-Drehmoment (gemessen, sonst genähert); Lauf: Schrittfrequenz (Python `_fmt_cadence_torque`). */
internal fun fmtCadenceTorque(sm: Map<String, Any?>, sport: Any?): String {
    if (sport == "running") {
        val spm = sm["avg_cadence_spm"]
        return if (Py.truthy(spm)) "${Py.str(spm)} spm" else "-"
    }
    val cad = sm["avg_cadence"]
    if (!Py.truthy(cad)) return "-"
    val measured = sm["avg_torque"]
    val trq = if (Py.truthy(measured)) Py.num(measured) else derivedTorque(sm["avg_power"], cad)
    return if (trq != null && trq != 0.0) "${Py.str(cad)} rpm / ${RPy.fixed(trq, 1)} Nm" else "${Py.str(cad)} rpm"
}

/**
 * Arbeit als Text: gemessen (`work_kj`), sonst genähert aus Ø Leistung × Bewegungszeit (ältere Cache-Einträge)
 * und mit „≈“ gekennzeichnet; `null` ohne Leistung (Python `_fmt_work`).
 */
internal fun fmtWork(sm: Map<String, Any?>): String? {
    val work = sm["work_kj"]
    if (Py.truthy(work)) return "${Py.str(work)} kJ"
    val p = Py.num(sm["avg_power"])
    val d = Py.num(sm["duration_sec"])
    if (p != null && d != null && p > 0 && d > 0) return "≈${(p * d / 1000.0 + 0.5).toLong()} kJ"
    return null
}

/** Arbeit (kJ) und verbrauchte Kohlenhydrate für Übersichtstabellen (Python `_fmt_work_carbs`). */
internal fun fmtWorkCarbs(sm: Map<String, Any?>): String {
    val parts = ArrayList<String>()
    fmtWork(sm)?.let { parts.add(it) }
    val carbs = sm["carbs_used_g"]
    if (Py.truthy(carbs)) parts.add("${Py.str(carbs)} g KH")
    return if (parts.isEmpty()) "-" else parts.joinToString(" / ")
}

/** Lesbare Umgebung zu den Schlüsseln aus `mdActivityBlock` ("Lauf"/"drinnen"/"draussen"), Python `ENV_LABELS`. */
internal val ENV_LABELS = mapOf(
    "drinnen" to "Rolle / Smart-Trainer (drinnen)",
    "draussen" to "Strasse (draussen)",
    "Lauf" to "Lauf",
)

/** FTP, die für diese Einheit galt: eigener Wert der Einheit, sonst passende Profil-FTP. */
fun activityFtp(act: Map<String, Any?>?, profile: Map<String, Any?>? = null): Long? {
    val a = act ?: emptyMap()
    val sm = asMap(a["session_metrics"])
    val own = RPy.safeInt(pyOr(sm["ftp_w"], a["icu_ftp"]))
    if (own != null && own > 0) return own

    val prof = profile ?: emptyMap()
    val sport = pyOr(a["sport"], sportOf(a["type"]))
    if (sport == "running") return RPy.safeInt(asMap(prof["running"])["run_ftp"])
    val cyc = asMap(prof["cycling"])
    val preferred = if (isIndoor(a)) cyc["ftp_indoor"] else cyc["ftp_outdoor"]
    // Ohne eigene Indoor-FTP gilt auf der Rolle die Outdoor-FTP (so rechnet auch Intervals.icu).
    return RPy.safeInt(pyOr(pyOr(preferred, cyc["ftp_outdoor"]), cyc["ftp"]))
}

/**
 * Körpergewicht am Tag dieser Einheit (für W/kg): Gewicht der Einheit → Wellness-Gewicht des Tages →
 * Profilgewicht. Der letzte Fall liefert den rohen Profilwert (wie in Python, ohne Umwandlung).
 */
fun activityWeight(act: Map<String, Any?>?, profile: Map<String, Any?>? = null, wellnessMap: Map<String, Any?>? = null): Any? {
    val a = act ?: emptyMap()
    val sm = asMap(a["session_metrics"])
    val own = RPy.safeFloat(pyOr(sm["weight_kg"], a["icu_weight"]))
    if (own != null && own > 0) return own

    val day = Py.str(pyOr(a["date"], pyOr(a["start_date_local"], ""))).take(10)
    if (!wellnessMap.isNullOrEmpty() && day.isNotEmpty()) {
        val fromWellness = RPy.safeFloat(asMap(wellnessMap[day])["weight_kg"])
        if (fromWellness != null && fromWellness > 0) return fromWellness
    }
    val prof = profile ?: emptyMap()
    return pyOr(asMap(prof["cycling"])["weight_kg"], asMap(prof["running"])["weight_kg"])
}

/** Letztes Gewicht an oder vor [target] aus aufsteigend sortierten (Datum, Record)-Paaren. */
private fun weightOnOrBefore(days: List<Pair<String, Map<String, Any?>>>, target: String): Any? {
    var found: Any? = null
    for ((day, rec) in days) {
        if (day > target) break
        if (Py.truthy(rec["weight_kg"])) found = rec["weight_kg"]
    }
    return found
}

/**
 * Tagesaktuelle Körperwerte aus den Wellness-Daten: Gewicht (letzter Wert, Wiegetage),
 * 7-/28-Tage-Mittel, Veränderung gegenüber vor 28 Tagen, Körperfett, VO2max.
 */
fun summarizeBodyMetrics(wellnessMap: Map<String, Any?>?, today: LocalDate = LocalDate.now()): LinkedHashMap<String, Any?> {
    if (wellnessMap.isNullOrEmpty()) return LinkedHashMap()
    val todayIso = today.format(ISO_DAY)
    val days: List<Pair<String, Map<String, Any?>>> = wellnessMap.entries
        .mapNotNull { (d, rec) ->
            val m = Dyn.obj(rec) ?: return@mapNotNull null
            val day = d.take(10)
            if (day <= todayIso) day to m else null
        }
        .sortedBy { it.first }
    if (days.isEmpty()) return LinkedHashMap()

    val out = LinkedHashMap<String, Any?>()
    val weighed = days.filter { Py.truthy(it.second["weight_kg"]) }
    if (weighed.isNotEmpty()) {
        val (lastDay, last) = weighed.last()
        out["weight_kg"] = RPy.roundAny(last["weight_kg"], 2)
        out["weight_date"] = lastDay
        out["weight_measured"] = Py.truthy(last["body_fat_pct"])

        // Mittel nur über echte Wiegetage (Körperfett vorhanden): Der Sync schreibt an Tagen ohne
        // Wiegen das letzte Gewicht fort. Ohne Körperfett-Angaben zählen alle Tage.
        val realDays = weighed.filter { Py.truthy(it.second["body_fat_pct"]) }.ifEmpty { weighed }

        fun windowMean(n: Long): Double? {
            val since = today.minusDays(n - 1).format(ISO_DAY)
            val values = realDays.filter { it.first >= since }.map { Py.num(it.second["weight_kg"])!! }
            return if (values.isNotEmpty()) RPy.round(values.sumPy() / values.size, 2) else null
        }

        out["weight_avg_7d"] = windowMean(7)
        out["weight_avg_28d"] = windowMean(28)
        val before = weightOnOrBefore(days, today.minusDays(28).format(ISO_DAY))
        if (Py.truthy(before)) out["weight_change_28d"] = RPy.roundAny(RPy.subAny(last["weight_kg"], before), 2)
    }

    val measured = days.filter { Py.truthy(it.second["body_fat_pct"]) }
    if (measured.isNotEmpty()) {
        val (mDay, mRec) = measured.last()
        out["body_fat_pct"] = RPy.roundAny(mRec["body_fat_pct"], 1)
        out["last_weigh_in_date"] = mDay
        val since = today.minusDays(27).format(ISO_DAY)
        out["weigh_ins_28d"] = measured.count { it.first >= since }.toLong()
    }

    val vo2 = days.filter { Py.truthy(it.second["vo2max"]) }
    if (vo2.isNotEmpty()) {
        out["vo2max"] = vo2.last().second["vo2max"]
        out["vo2max_date"] = vo2.last().first
    }
    return out
}

/**
 * Baut das Aktivitäts-Dict aus Grunddaten, Detaildaten, Intervallen und Kontext.
 * [rawIntervals] ist die Liste der Intervall-Laps aus der API (Nicht-Dicts werden übersprungen).
 */
fun extractMetrics(
    basic: Map<String, Any?>,
    details: Map<String, Any?>,
    rawIntervals: List<Any?>?,
    wellnessForDate: Map<String, Any?>? = null,
    deepAnalysis: Map<String, Any?>? = null,
    contextFactors: Map<String, Any?>? = null,
    hrvSummary: Map<String, Any?>? = null,
): LinkedHashMap<String, Any?> {
    val data = LinkedHashMap<String, Any?>()
    data.putAll(basic)
    data.putAll(details)

    val avgPower = RPy.safeInt(data["icu_average_watts"])
    val normPower = RPy.safeInt(data["icu_weighted_avg_watts"])
    val hasPowerData = avgPower != null && avgPower > 0

    var rawIf = RPy.safeFloat(data["icu_intensity"])
    if (rawIf != null && rawIf != 0.0 && rawIf > 5) rawIf /= 100.0

    val sport = sportOf(data["type"])

    val powerZonesSec = parseZoneTimes(data["icu_zone_times"])

    // Das Feld heisst `pace_zone_times`. `gap_zone_times` ist die steigungsbereinigte Variante,
    // die intervals.icu bevorzugt, wenn im Profil `use_gap_zone_times` gesetzt ist.
    val paceZonesSec: LinkedHashMap<String, Any?>
    val paceZonesBasis: String
    if (Py.truthy(data["use_gap_zone_times"]) && Py.truthy(data["gap_zone_times"])) {
        paceZonesSec = parseZoneTimes(data["gap_zone_times"])
        paceZonesBasis = "GAP (steigungsbereinigt)"
    } else {
        paceZonesSec = parseZoneTimes(pyOr(data["pace_zone_times"], data["icu_pace_zone_times"]))
        paceZonesBasis = "Pace"
    }

    val hrZonesSec = parseZoneTimes(pyOr(data["icu_hr_zone_times"], data["hr_zone_times"]))

    // Zonengrenzen der Aktivität sichern, damit der Bericht sie ausweisen kann.
    val zoneBounds = zoneBoundsFromActivity(data)

    val hrrData = data["icu_hrr"] ?: LinkedHashMap<String, Any?>()
    val hrrValue = Dyn.obj(hrrData)?.get("hrr")

    // Subjektives Feedback & Metadaten
    val feelVal = RPy.safeInt(data["feel"])
    // RPE (1–10): Intervals.icu führt die selbst eingetragene Belastung in `icu_rpe` (Eingabe in Intervals.icu
    // oder ErgCockpit); `perceived_exertion` stammt aus importierten Aktivitäten (z. B. Strava). Eigene Angabe zuerst.
    val rpeVal = RPy.safeFloat(data["icu_rpe"]) ?: RPy.safeFloat(data["perceived_exertion"])
    val trainerVal = if (data.containsKey("trainer")) data["trainer"] else null
    val descVal = Py.str(pyOr(data["description"], pyOr(data["icu_athlete_comments"], ""))).trim().ifEmpty { null }

    val sm = LinkedHashMap<String, Any?>()
    sm["duration_sec"] = RPy.safeInt(data["moving_time"])
    sm["elapsed_time_sec"] = RPy.safeInt(data["elapsed_time"])
    sm["distance_m"] = RPy.safeFloat(data["distance"])
    sm["elevation_gain_m"] = RPy.safeFloat(data["total_elevation_gain"])
    sm["elevation_loss_m"] = RPy.safeFloat(data["total_elevation_loss"])
    sm["avg_power"] = avgPower
    sm["max_power"] = RPy.safeInt(data["icu_pm_p_max"])
    sm["norm_power"] = normPower
    sm["avg_hr"] = RPy.safeInt(data["average_heartrate"])
    sm["max_hr"] = RPy.safeInt(data["max_heartrate"])
    sm["avg_cadence"] = RPy.safeInt(data["average_cadence"])
    sm["avg_torque"] = RPy.safeFloat(data["average_torque"])
    sm["training_stress_score"] = RPy.safeInt(data["icu_training_load"])
    sm["intensity_factor"] = rawIf
    sm["variability_index"] = RPy.safeFloat(data["icu_variability_index"])
    sm["efficiency_factor"] = RPy.safeFloat(data["icu_efficiency_factor"])
    sm["aerobic_decoupling"] = RPy.safeFloat(data["decoupling"])
    sm["calories"] = RPy.safeInt(data["calories"])
    sm["carbs_used_g"] = RPy.safeInt(data["carbs_used"])
    sm["work_kj"] = workKj(data["icu_joules"])
    sm["ctl_fitness"] = RPy.safeFloat(data["icu_ctl"])
    sm["atl_fatigue"] = RPy.safeFloat(data["icu_atl"])
    sm["joules_above_ftp"] = RPy.safeInt(data["icu_joules_above_ftp"])
    sm["max_wbal_depletion"] = RPy.safeInt(data["icu_max_wbal_depletion"])
    sm["heart_rate_recovery"] = RPy.safeInt(hrrValue)
    sm["polarization_index"] = RPy.safeFloat(data["polarization_index"])
    sm["power_zones_sec"] = powerZonesSec
    sm["hr_zones_sec"] = hrZonesSec
    sm["feel"] = feelVal
    sm["perceived_exertion"] = rpeVal
    sm["trainer"] = trainerVal
    // Stand am Trainingstag: Tagesgewicht (Withings) und die jeweils gültige FTP.
    sm["weight_kg"] = RPy.safeFloat(data["icu_weight"])
    sm["ftp_w"] = RPy.safeInt(data["icu_ftp"])
    sm["eftp_w"] = RPy.safeInt(data["icu_rolling_ftp"])

    // --- Lauf-spezifische Kennzahlen (Pace/GAP/Cadence/Stride) ---
    if (sport == "running") {
        sm["avg_pace_sec_per_km"] = speedToPace(data["average_speed"])
        sm["gap_pace_sec_per_km"] = speedToPace(data["gap"])
        val rawCad = RPy.safeFloat(data["average_cadence"])
        sm["avg_cadence_spm"] = if (rawCad != null && rawCad != 0.0) Py.round(rawCad * 2) else null
        sm["avg_stride_m"] = RPy.safeFloat(data["average_stride"])
        if (paceZonesSec.isNotEmpty()) sm["pace_zones_sec"] = paceZonesSec
    }
    if (!hrvSummary.isNullOrEmpty()) sm.putAll(hrvSummary)

    val processed = ArrayList<LinkedHashMap<String, Any?>>()
    (rawIntervals ?: emptyList()).forEachIndexed { i, lapAny ->
        val lap = Dyn.obj(lapAny) ?: return@forEachIndexed
        val dur = RPy.safeInt(pyGet(lap, "moving_time", lap["elapsed_time"]))
        if (dur == null || dur == 0L || dur < 5) return@forEachIndexed

        val type = if (lap.containsKey("type")) Py.str(lap["type"]) else ""
        val interval = LinkedHashMap<String, Any?>()
        interval["interval_number"] = (i + 1).toLong()
        interval["label"] = Py.str(pyOr(lap["label"], pyGet(lap, "type", "Interval ${i + 1}")))
        interval["start_offset_sec"] = RPy.safeInt(lap["start_time"])
        interval["duration_sec"] = dur
        interval["avg_power"] = RPy.safeInt(lap["average_watts"])
        interval["max_power"] = RPy.safeInt(lap["max_watts"])
        interval["norm_power"] = RPy.safeInt(lap["weighted_average_watts"])
        interval["avg_hr"] = RPy.safeInt(lap["average_heartrate"])
        interval["max_hr"] = RPy.safeInt(lap["max_heartrate"])
        interval["min_hr"] = RPy.safeInt(lap["min_heartrate"])
        interval["avg_cadence"] = RPy.safeInt(lap["average_cadence"])
        interval["avg_torque"] = RPy.safeFloat(lap["average_torque"])
        interval["distance_m"] = RPy.safeFloat(lap["distance"])
        interval["elevation_gain_m"] = RPy.safeFloat(lap["total_elevation_gain"])
        interval["elevation_loss_m"] = RPy.safeFloat(lap["total_elevation_loss"])
        interval["intensity_pct"] = RPy.safeFloat(lap["intensity"])
        interval["joules_above_ftp"] = RPy.safeInt(lap["joules_above_ftp"])
        interval["wbal_min"] = RPy.safeInt(lap["wbal_min"])
        interval["decoupling"] = RPy.safeFloat(lap["decoupling"])
        interval["is_work_interval"] = type.uppercase() == "WORK"
        if (sport == "running") {
            interval["avg_pace_sec_per_km"] = speedToPace(lap["average_speed"])
            interval["gap_pace_sec_per_km"] = speedToPace(lap["gap"])
        }
        // Nur vorhanden, wenn die Aufzeichnung DFA α1 / Atemfrequenz enthält.
        val dfaIv = RPy.safeFloat(lap["average_dfa_a1"])
        if (dfaIv != null && dfaIv > 0) interval["avg_dfa_a1"] = Py.round(dfaIv, 2)
        val respIv = RPy.safeFloat(lap["average_respiration"])
        if (respIv != null && respIv > 0) interval["avg_respiration"] = Py.round(respIv, 1)
        processed.add(interval)
    }

    val result = LinkedHashMap<String, Any?>()
    result["id"] = Py.str(data["id"])
    result["date"] = Py.str(pyGet(data, "start_date_local", ""))
    result["name"] = Py.str(pyGet(data, "name", "Unbenannt"))
    result["type"] = Py.str(pyGet(data, "type", "Ride"))
    result["sport"] = sport
    result["source"] = "intervals.icu"
    result["description"] = descVal
    result["has_power_data"] = hasPowerData
    result["session_metrics"] = sm
    result["intervals"] = processed

    // Zonengrenzen zum Zeitpunkt der Einheit — genauer als das heutige Profil.
    if (zoneBounds.values.any { it.isNotEmpty() }) result["zone_bounds"] = zoneBounds
    if (paceZonesSec.isNotEmpty()) result["pace_zones_basis"] = paceZonesBasis
    if (!wellnessForDate.isNullOrEmpty()) result["recovery_context"] = wellnessForDate
    if (!deepAnalysis.isNullOrEmpty()) result["deep_analysis"] = deepAnalysis
    if (!contextFactors.isNullOrEmpty()) result["context_factors"] = contextFactors
    return result
}

/**
 * Entfernt rekursiv None, leere Strings und leere Dicts/Listen; 0, 0.0 und False bleiben.
 * Zonengrenzen ([ZoneBound], entspricht einem Python-Tupel) bleiben unangetastet.
 */
fun pruneEmptyAndNulls(obj: Any?): Any? {
    return when (obj) {
        is Map<*, *> -> {
            val cleaned = LinkedHashMap<String, Any?>()
            for ((k, v) in obj) {
                if (v == null || v == "") continue
                val pruned = pruneEmptyAndNulls(v)
                if (pruned == null || (isEmptyContainer(pruned))) continue
                cleaned[k.toString()] = pruned
            }
            cleaned
        }
        is List<*> -> {
            val cleaned = ArrayList<Any?>()
            for (item in obj) {
                if (item == null || item == "") continue
                val pruned = pruneEmptyAndNulls(item)
                if (pruned != null && !isEmptyContainer(pruned)) cleaned.add(pruned)
            }
            cleaned
        }
        else -> obj
    }
}

private fun isEmptyContainer(v: Any?): Boolean = when (v) {
    is Map<*, *> -> v.isEmpty()
    is List<*> -> v.isEmpty()
    else -> false
}

/**
 * Filtert Intervall-Listen auf Arbeitsabschnitte (Work-Laps). Ohne WORK-Markierung bleiben bei
 * mehr als 5 Abschnitten die 5 signifikantesten (avg_power × Dauer), chronologisch sortiert.
 */
fun filterWorkIntervals(intervals: List<Map<String, Any?>>?, maxLaps: Int = 15): List<Map<String, Any?>> {
    if (intervals.isNullOrEmpty()) return emptyList()
    fun significance(x: Map<String, Any?>): Double =
        (Py.num(x["avg_power"]) ?: 0.0) * (Py.num(x["duration_sec"]) ?: 0.0)
    fun number(x: Map<String, Any?>): Double = Py.num(x["interval_number"]) ?: 0.0

    val workLaps = intervals.filter { it["is_work_interval"] == true }
    if (workLaps.isNotEmpty()) {
        if (workLaps.size > maxLaps) {
            return workLaps.sortedByDescending { significance(it) }.take(maxLaps).sortedBy { number(it) }
        }
        return workLaps
    }
    if (intervals.size <= 5) return intervals
    return intervals.sortedByDescending { significance(it) }.take(5).sortedBy { number(it) }
}

/** Optimiert eine Aktivität für den Historien-Export (gestufte Tiefe, Redundanzabbau). */
fun optimizeActivityForHistory(activity: Map<String, Any?>, isRecent: Boolean = false): LinkedHashMap<String, Any?> {
    val actCopy = LinkedHashMap(activity)

    // 1. recovery_context entfernen (Redundanz zu wellness_daily)
    actCopy.remove("recovery_context")
    // Interner Vermerk des Kurven-Nachlaufs; steuert den Abruf und gehört nicht in den Export.
    actCopy.remove("power_curve_unavailable")
    actCopy.remove(DEEP_MISSING_FLAG)
    actCopy.remove(DEEP_DONE_FLAG)

    // 2. deep_analysis anpassen
    val deep = Dyn.obj(actCopy["deep_analysis"])
    if (deep != null && deep.isNotEmpty()) {
        val dCopy = LinkedHashMap(deep)
        dCopy.remove("power_timeseries")
        dCopy.remove("pace_timeseries")
        dCopy.remove(SERIES_PROFILE_KEY)
        if (!isRecent) {
            dCopy.remove("power_distribution")
            dCopy.remove("pace_distribution")
            dCopy.remove("pacing_segments")
            dCopy.remove("coasting_stats")
        }
        actCopy["deep_analysis"] = dCopy
    }

    // 3. Intervalle anpassen
    if (isRecent) {
        val raw = actCopy["intervals"]
        val rawList = (if (actCopy.containsKey("intervals")) raw else ArrayList<Any?>()) as? List<*>
        val asMaps = rawList?.map { Dyn.obj(it) ?: emptyMap() }
        actCopy["intervals"] = filterWorkIntervals(asMaps)
    } else {
        actCopy.remove("intervals")
    }
    return actCopy
}

/**
 * Erstellt das fertige Export-Dictionary.
 * mode "quick": volle Detailtiefe. mode "history": gestufte Optimierung ohne Zeitreihen.
 * [now] ersetzt `datetime.now()` für den Fall, dass kein gültiges Datum vorliegt.
 */
fun buildFinalJson(
    activitiesList: List<Map<String, Any?>>,
    profile: Map<String, Any?>?,
    wellnessMap: Map<String, Any?>? = null,
    mode: String = "quick",
    recentDays: Int = 30,
    now: LocalDateTime = LocalDateTime.now(),
): LinkedHashMap<String, Any?> {
    // Python: sorted(..., key=x.get("date", ""), reverse=True) — stabil, absteigend.
    val sorted = activitiesList.sortedWith(compareByDescending<Map<String, Any?>> { Py.str(pyGet(it, "date", "")) })
        .toMutableList()

    val profCopy = LinkedHashMap<String, Any?>()
    if (profile != null) profCopy.putAll(profile)
    if (mode == "quick" && sorted.isNotEmpty()) {
        val sportsPresent = sorted.map { it["sport"] }.toSet()
        if (sportsPresent == setOf<Any?>("cycling")) profCopy.remove("running")
        else if (sportsPresent == setOf<Any?>("running")) profCopy.remove("cycling")
    }

    var outActivities: List<Map<String, Any?>> = sorted
    if (mode == "history") {
        var latest: LocalDate? = null
        for (a in sorted) {
            val dStr = Py.str(pyGet(a, "date", "")).take(10)
            if (dStr.length == 10 && Regex("""\d{4}-\d{2}-\d{2}""").matches(dStr)) {
                try {
                    latest = LocalDate.parse(dStr, ISO_DAY)
                    break
                } catch (e: java.time.DateTimeException) {
                    // ungültiges Datum (z. B. 2026-02-30): wie Python weitersuchen
                }
            }
        }
        val latestDate: LocalDate = latest ?: now.toLocalDate()
        val cutoff = latestDate.minusDays(recentDays.toLong()).format(ISO_DAY)

        outActivities = sorted.map { act ->
            val actDate = Py.str(pyGet(act, "date", "")).take(10)
            val isRecent = if (actDate.isNotEmpty()) actDate >= cutoff else false
            optimizeActivityForHistory(act, isRecent)
        }
    }

    val final = LinkedHashMap<String, Any?>()
    final["user_profile"] = profCopy
    final["activities"] = outActivities
    if (!wellnessMap.isNullOrEmpty()) {
        final["wellness_daily"] = wellnessMap.entries.sortedBy { it.key }.map { (date, rec) ->
            val row = LinkedHashMap<String, Any?>()
            row["date"] = date
            Dyn.obj(rec)?.let { row.putAll(it) }
            row
        }
    }
    @Suppress("UNCHECKED_CAST")
    return tuplesToLists(pruneEmptyAndNulls(final)) as LinkedHashMap<String, Any?>
}

/** Wandelt [ZoneBound] in die Listenform, die JSON ausgibt: `[untere, obere, Name]`. */
internal fun tuplesToLists(v: Any?): Any? = when (v) {
    is ZoneBound -> arrayListOf(v.low, v.high, v.name)
    is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> for ((k, x) in v) m[k.toString()] = tuplesToLists(x) }
    is List<*> -> ArrayList<Any?>().also { l -> for (x in v) l.add(tuplesToLists(x)) }
    else -> v
}
