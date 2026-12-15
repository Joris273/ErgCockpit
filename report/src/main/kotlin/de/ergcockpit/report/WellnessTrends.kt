package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.exp
import kotlin.math.ln

// Erholungs-Verdichtung, Anomalien, HRV-Phasen, Referenzkontext und Effort-Klassifikation
// (intervals_analysis.py Zeilen 1536–1941 und 1944–1950).

/** Ein Wellness-Tag: ISO-Datum und Record (nur Dicts). */
typealias DayRecord = Pair<String, Map<String, Any?>>

private val ISO_DAY_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
private val ISO_DAY_RE = Regex("""\d{4}-\d{2}-\d{2}""")

/** `datetime.strptime(s, "%Y-%m-%d")` als LocalDate; null bei ungültigem Format. */
internal fun parseIsoDay(s: String): LocalDate? {
    if (!ISO_DAY_RE.matches(s)) return null
    return try {
        LocalDate.parse(s, ISO_DAY_FMT)
    } catch (e: DateTimeException) {
        null
    }
}

/** Nur die Tage mit Dict-Record, nach Datum aufsteigend (Python `sorted(wellness_map.items())`). */
internal fun wellnessDays(wellnessMap: Map<String, Any?>?): List<DayRecord> =
    (wellnessMap ?: emptyMap()).entries.sortedBy { it.key }.mapNotNull { (d, r) ->
        Dyn.obj(r)?.let { d to it }
    }

/** Verdichtet tägliche Erholungsdaten zu Monatswerten (Mittel, Spanne, Form zum Monatsende). */
fun aggregateWellnessMonthly(wellnessMap: Map<String, Any?>?): LinkedHashMap<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    if (wellnessMap.isNullOrEmpty()) return out

    val byMonth = LinkedHashMap<String, MutableList<Map<String, Any?>>>()
    for ((date, record) in wellnessMap.entries.sortedBy { it.key }) {
        byMonth.getOrPut(date.take(7)) { ArrayList() }.add(Dyn.obj(record) ?: continue)
    }

    for ((month, records) in byMonth) {
        if (records.isEmpty()) continue
        val hrvValues = records.map { it["hrv"] }.filter { Py.isNum(it) }
        val formRecords = records.filter { it["ctl_fitness"] != null }
        val last = formRecords.lastOrNull() ?: records.last()

        out[month] = linkedMapOf<String, Any?>(
            "days" to records.size.toLong(),
            "hrv_mean" to mean(hrvValues),
            "hrv_min" to (if (hrvValues.isNotEmpty()) pyMinOfList(hrvValues) else null),
            "hrv_max" to (if (hrvValues.isNotEmpty()) pyMaxOfList(hrvValues) else null),
            "resting_hr_mean" to mean(records.map { it["resting_hr"] }),
            "sleep_hours_mean" to mean(records.map { it["sleep_hours"] }),
            "sleep_score_mean" to mean(records.map { it["sleep_score"] }),
            "stress_mean" to mean(records.map { it["stress"] }),
            "weight_mean" to mean(records.map { it["weight_kg"] }),
            "body_fat_mean" to mean(records.map { it["body_fat_pct"] }),
            "ctl_fitness" to last["ctl_fitness"],
            "atl_fatigue" to last["atl_fatigue"],
            "form_tsb" to last["form_tsb"],
        )
    }
    return out
}

/**
 * Werte eines Feldes aus den [lengthDays] Kalendertagen vor [endDate] (minus [offsetDays]).
 * Nach Kalendertagen, nicht nach Zeilen: Fehlen Tage, reicht das Fenster nicht unbemerkt weiter zurück.
 */
internal fun calendarWindow(
    days: List<DayRecord>, endDate: Any?, lengthDays: Int, field: String, offsetDays: Int = 0,
): List<Any?> {
    val parsed = parseIsoDay(Py.str(endDate).take(10)) ?: return emptyList()
    val end = parsed.minusDays(offsetDays.toLong())
    val first = end.minusDays(lengthDays.toLong()).format(ISO_DAY_FMT)
    val last = end.format(ISO_DAY_FMT)
    return days.filter { (d, r) ->
        val day = d.take(10)
        first <= day && day < last && Py.isNum(r[field])
    }.map { it.second[field] }
}

/** Alle Einzeltage mit HRV unter rollierender Baseline − 1 SD (30 Kalendertage davor). */
private fun allWellnessAnomalies(wellnessMap: Map<String, Any?>?): List<LinkedHashMap<String, Any?>> {
    if (wellnessMap.isNullOrEmpty()) return emptyList()
    val days = wellnessDays(wellnessMap)
    val out = ArrayList<LinkedHashMap<String, Any?>>()
    for ((date, record) in days) {
        val hrvRaw = record["hrv"]
        val hrv = pyNumIncBool(hrvRaw) ?: continue

        val window = calendarWindow(days, date, WELLNESS_BASELINE_WINDOW_DAYS, "hrv")
        if (window.size < WELLNESS_BASELINE_MIN_DAYS) continue

        val baseline = mean(window) ?: continue
        val spread = stdev(window)
        if (spread == null || spread == 0.0) continue

        if (hrv < baseline - spread) {
            out.add(linkedMapOf(
                "date" to date,
                "hrv" to RPy.roundAny(hrvRaw, 1),
                "baseline" to RPy.round(baseline, 1),
                "deviation_pct" to RPy.round((hrv - baseline) / baseline * 100.0, 1),
                "resting_hr" to record["resting_hr"],
                "sleep_hours" to record["sleep_hours"],
                "comments" to record["comments"],
            ))
        }
    }
    return out
}

/** Einzeltage mit HRV-Abweichung: die [limit] deutlichsten, chronologisch ausgegeben. */
fun detectWellnessAnomalies(wellnessMap: Map<String, Any?>?, limit: Int = 25): List<LinkedHashMap<String, Any?>> {
    val anomalies = allWellnessAnomalies(wellnessMap).sortedBy { Py.num(it["deviation_pct"])!! }
    return anomalies.take(limit).sortedBy { it["date"] as String }
}

/** Gesamtzahl der HRV-Anomalien (ohne Begrenzung). */
fun countWellnessAnomalies(wellnessMap: Map<String, Any?>?): Int = allWellnessAnomalies(wellnessMap).size

/**
 * Zusammenhängende Phasen, in denen das 7-Tage-Mittel von ln rMSSD unter der Baseline − 1 SD liegt.
 * Liefert je Phase von, bis, Tage, tiefsten 7-Tage-Wert (ms) und Baseline (ms).
 */
fun hrvTrendPhases(wellnessMap: Map<String, Any?>?): List<LinkedHashMap<String, Any?>> {
    if (wellnessMap.isNullOrEmpty()) return emptyList()
    val days = wellnessDays(wellnessMap)
    val lnDays: List<DayRecord> = days.mapNotNull { (d, r) ->
        val h = r["hrv"]
        if (Py.isNum(h) && Py.num(h)!! > 0) d to mapOf("ln" to ln(Py.num(h)!!)) else null
    }

    class Flag(val date: String, val roll: Double, val baseMean: Double)
    val flagged = ArrayList<Flag>()
    for ((date, _) in lnDays) {
        val day = parseIsoDay(date.take(10)) ?: continue
        val nxt = day.plusDays(1).format(ISO_DAY_FMT)
        val week = calendarWindow(lnDays, nxt, HRV_TREND_DAYS, "ln")
        if (week.size < HRV_TREND_MIN_VALUES) continue
        val base = calendarWindow(lnDays, nxt, WELLNESS_BASELINE_WINDOW_DAYS, "ln", offsetDays = HRV_TREND_DAYS)
        if (base.size < WELLNESS_BASELINE_MIN_DAYS) continue
        val baseMean = mean(base)!!
        val baseSd = stdev(base)
        val rollMean = mean(week)!!
        if (baseSd != null && baseSd != 0.0 && rollMean < baseMean - baseSd) {
            flagged.add(Flag(date.take(10), rollMean, baseMean))
        }
    }

    class Phase(val from: String, var to: String, var days: Long, var roll: Double, var baseMean: Double)
    val phases = ArrayList<Phase>()
    for (f in flagged) {
        if (phases.isNotEmpty()) {
            val lastEnd = parseIsoDay(phases.last().to)!!
            val cur = parseIsoDay(f.date)!!
            if (ChronoUnit.DAYS.between(lastEnd, cur) <= 1) {
                val ph = phases.last()
                ph.to = f.date
                ph.days += 1
                if (f.roll < ph.roll) {
                    ph.roll = f.roll
                    ph.baseMean = f.baseMean
                }
                continue
            }
        }
        phases.add(Phase(f.date, f.date, 1L, f.roll, f.baseMean))
    }
    return phases.map { ph ->
        val lowest = exp(ph.roll)
        val baseline = exp(ph.baseMean)
        linkedMapOf<String, Any?>(
            "from" to ph.from,
            "to" to ph.to,
            "days" to ph.days,
            "lowest_ms" to RPy.round(lowest, 1),
            "baseline_ms" to RPy.round(baseline, 1),
            "deviation_pct" to RPy.round((lowest / baseline - 1) * 100.0, 1),
        )
    }
}

/** Baseline eines Wellness-Feldes für die Tage vor [beforeDate]; leer bei weniger als 10 Werten. */
fun wellnessBaseline(
    wellnessMap: Map<String, Any?>?,
    beforeDate: String?,
    field: String = "hrv",
    windowDays: Int = WELLNESS_BASELINE_WINDOW_DAYS,
): LinkedHashMap<String, Any?> {
    if (wellnessMap.isNullOrEmpty() || beforeDate.isNullOrEmpty()) return LinkedHashMap()
    val values = calendarWindow(wellnessDays(wellnessMap), beforeDate, windowDays, field)
    if (values.size < WELLNESS_BASELINE_MIN_DAYS) return LinkedHashMap()
    return linkedMapOf("mean" to mean(values), "stdev" to stdev(values), "days" to values.size.toLong())
}

/** Vereinheitlicht Zeitreihen-Stützpunkte auf {t, w, hr, pace} (Sekunden, Watt, bpm, sek/km). */
internal fun normalizeSeriesPoint(p: Map<String, Any?>): LinkedHashMap<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    when {
        p.containsKey("t") -> out["t"] = if (Py.isNum(p["t"])) Py.round(Py.num(p["t"])!!) else p["t"]
        p.containsKey("t_min") -> out["t"] = if (Py.isNum(p["t_min"])) Py.round(Py.num(p["t_min"])!! * 60.0) else null
        else -> out["t"] = null
    }
    val w = if (Py.isNum(p["w"])) p["w"] else p["avg_w"]
    if (Py.isNum(w)) out["w"] = Py.round(Py.num(w)!!)
    val hr = if (Py.isNum(p["hr"])) p["hr"] else p["avg_hr"]
    if (Py.isNum(hr)) out["hr"] = Py.round(Py.num(hr)!!)
    val pace = if (Py.isNum(p["pace"])) p["pace"] else p["pace_sec_per_km"]
    if (Py.isNum(pace)) out["pace"] = Py.round(Py.num(pace)!!)
    return out
}

/** Verdichtet eine downgesampelte Zeitreihe auf wenige Stützpunkte (~60), damit Verlauf und Drift sichtbar bleiben. */
fun condenseSeries(series: List<Map<String, Any?>>?, maxPoints: Int = 60): List<LinkedHashMap<String, Any?>> {
    val points = (series ?: emptyList()).mapNotNull { Dyn.obj(it) }.map { normalizeSeriesPoint(it) }
    if (points.isEmpty() || maxPoints <= 0) return emptyList()
    if (points.size <= maxPoints) return points

    val bucket = points.size.toDouble() / maxPoints
    val out = ArrayList<LinkedHashMap<String, Any?>>()
    for (i in 0 until maxPoints) {
        val start = (i * bucket).toInt()
        val end = maxOf(((i + 1) * bucket).toInt(), start + 1)
        val chunk = RPy.slice(points, start, end)
        if (chunk.isEmpty()) continue
        val merged = linkedMapOf<String, Any?>("t" to chunk[0]["t"])
        for (key in listOf("w", "hr", "pace")) {
            val values = chunk.filter { Py.isNum(it[key]) }.map { Py.num(it[key])!! }
            if (values.isNotEmpty()) merged[key] = Py.round(values.sumPy() / values.size)
        }
        out.add(merged)
    }
    return out
}

/**
 * Ordnet eine Einheit in die vorangegangenen [days] Tage ein (Vergleich gleicher Sportart).
 * Leeres Dict, wenn keine Vergleichsdaten vorliegen.
 */
fun buildReferenceContext(
    activity: Map<String, Any?>?,
    historyActivities: List<Map<String, Any?>>?,
    days: Int = 90,
): LinkedHashMap<String, Any?> {
    if (activity.isNullOrEmpty() || historyActivities.isNullOrEmpty()) return LinkedHashMap()
    val actDate = Py.str(pyGet(activity, "date", "")).take(10)
    if (actDate.length != 10) return LinkedHashMap()
    val actDay = parseIsoDay(actDate) ?: return LinkedHashMap()
    val cutoff = actDay.minusDays(days.toLong()).format(ISO_DAY_FMT)

    val sport = pyGet(activity, "sport", "cycling")
    val actId = Py.str(activity["id"])
    val peers = historyActivities.filter { a ->
        val peerDate = Py.str(pyGet(a, "date", "")).take(10)
        a["sport"] == sport && Py.str(a["id"]) != actId && cutoff <= peerDate && peerDate < actDate
    }
    if (peers.isEmpty()) return LinkedHashMap()

    val curveKey = if (sport == "running") "pace_curve" else "power_curve"
    val lowerIsBetter = sport == "running"
    val ownCurve = asMap(asMap(activity["deep_analysis"])[curveKey])

    val curveRows = ArrayList<LinkedHashMap<String, Any?>>()
    for (label in if (lowerIsBetter) PACE_DISPLAY_DURATIONS else MMP_DISPLAY_DURATIONS) {
        val own = ownCurve[label]
        var best: Any? = null
        var bestDate: String? = null
        for (peer in peers) {
            val value = asMap(asMap(peer["deep_analysis"])[curveKey])[label]
            val v = pyNumIncBool(value) ?: continue
            val b = best?.let { Py.num(it)!! }
            if (b == null || (if (lowerIsBetter) v < b else v > b)) {
                best = value
                bestDate = Py.str(pyGet(peer, "date", "")).take(10)
            }
        }
        if (own == null && best == null) continue
        curveRows.add(linkedMapOf("duration" to label, "own" to own, "best" to best, "best_date" to bestDate))
    }

    val sm = asMap(activity["session_metrics"])
    val peerMetrics = peers.map { asMap(it["session_metrics"]) }

    fun rankOf(value: Any?, key: String, higherBetter: Boolean = true): Long? {
        if (value == null) return null
        val v = Py.num(value) ?: return null
        val others = peerMetrics.mapNotNull { pyNumIncBool(it[key]) }
        if (others.isEmpty()) return null
        val better = others.count { if (higherBetter) it > v else it < v }
        return better + 1L
    }

    return linkedMapOf(
        "days" to days.toLong(),
        "sessions" to peers.size.toLong(),
        "sport" to sport,
        "curve" to curveRows,
        "tss" to linkedMapOf<String, Any?>(
            "own" to sm["training_stress_score"],
            "mean" to mean(peerMetrics.map { it["training_stress_score"] }),
            "rank" to rankOf(sm["training_stress_score"], "training_stress_score"),
        ),
        "efficiency_factor" to linkedMapOf<String, Any?>(
            "own" to sm["efficiency_factor"],
            "mean" to mean(peerMetrics.map { it["efficiency_factor"] }),
            "rank" to rankOf(sm["efficiency_factor"], "efficiency_factor"),
        ),
        "duration_sec" to linkedMapOf<String, Any?>(
            "own" to sm["duration_sec"],
            "mean" to mean(peerMetrics.map { it["duration_sec"] }),
            "rank" to rankOf(sm["duration_sec"], "duration_sec"),
        ),
    )
}

/** Prozentgrenzen als aufsteigende Liste der erwarteten Länge; sonst null (Python `_zone_bounds_pct`). */
internal fun zoneBoundsPct(values: Any?, expectedLen: Int): List<Double>? {
    val items: List<Any?> = when (values) {
        null -> emptyList()
        is List<*> -> values
        is Map<*, *> -> values.keys.toList()
        else -> return null
    }
    val out = ArrayList<Double>()
    for (v in items) {
        val d = (if (v is String) RPy.safeFloat(v) else pyNumIncBool(v)) ?: return null
        out.add(d)
    }
    if (out.size != expectedLen) return null
    if (out != out.sorted()) return null
    return out
}

/** Sweetspot-Grenzen; bei ungültiger Angabe die Standardwerte. */
private fun sweetSpotBounds(ss: Any?): Pair<Double, Double> {
    val l = Dyn.list(ss) ?: return DEFAULT_SWEET_SPOT_PCT[0] to DEFAULT_SWEET_SPOT_PCT[1]
    if (l.size < 2) return DEFAULT_SWEET_SPOT_PCT[0] to DEFAULT_SWEET_SPOT_PCT[1]
    val low = RPy.safeFloat(l[0])
    val high = RPy.safeFloat(l[1])
    if (low == null || high == null) return DEFAULT_SWEET_SPOT_PCT[0] to DEFAULT_SWEET_SPOT_PCT[1]
    return low to high
}

/**
 * Ordnet eine erkannte Belastungsspitze einer Trainingsart zu. Rad über die eigenen Leistungszonen
 * (% FTP) und das Sweetspot-Band; Lauf über das Verhältnis zur Schwellengeschwindigkeit.
 */
fun classifyEffort(
    effort: Map<String, Any?>,
    ftp: Double? = null,
    thresholdSpeed: Double? = null,
    zones: Map<String, Any?>? = null,
): String {
    val duration = Py.num(orZero(effort["duration_sec"])) ?: 0.0
    val z = zones ?: emptyMap()

    if (effort.containsKey("avg_pace_sec_per_km")) {
        var pct: Double? = Py.num(effort["intensity_pct"])
        if (pct == null) {
            val pace = effort["avg_pace_sec_per_km"]
            if (thresholdSpeed != null && thresholdSpeed != 0.0 && Py.isNum(pace) && Py.num(pace)!! > 0) {
                pct = (1000.0 / Py.num(pace)!!) / thresholdSpeed * 100.0
            } else {
                return "Belastung"
            }
        }
        val paceBounds = zoneBoundsPct(z["pace_zones"], 7)
        val tempoUp = paceBounds?.get(2) ?: DEFAULT_RUN_CLASS_PCT[0]
        val thrUp = paceBounds?.get(4) ?: DEFAULT_RUN_CLASS_PCT[1]
        val vo2Up = paceBounds?.get(5) ?: DEFAULT_RUN_CLASS_PCT[2]
        if (pct > vo2Up) return if (duration <= 60) "Sprint" else "Anaerob"
        if (pct > thrUp) return "VO2max"
        if (pct > tempoUp) return "Schwelle"
        return "Tempo"
    }

    val power = effort["avg_power"]
    if (!(ftp != null && ftp != 0.0 && Py.truthy(power))) return "Belastung"

    val pct = Py.num(power)!! / ftp!! * 100.0
    val (ssLow, ssHigh) = sweetSpotBounds(pyOr(z["sweet_spot_pct"], DEFAULT_SWEET_SPOT_PCT))
    if (pct >= ssLow && pct <= ssHigh) return "Sweetspot"

    val bounds = zoneBoundsPct(z["power_zones"], 7) ?: DEFAULT_POWER_ZONES_PCT
    for ((upper, label) in bounds.zip(POWER_ZONE_CLASSES)) {
        if (pct <= upper) return label
    }
    return POWER_ZONE_CLASSES.last()
}

/** Python `%g` mit Genauigkeit 6 (für Zonenbänder wie „84“ oder „97.5“). */
internal fun fmtG(x: Double): String {
    if (x == 0.0) return "0"
    if (x.isNaN()) return "nan"
    if (x.isInfinite()) return if (x > 0) "inf" else "-inf"
    val bd = BigDecimal(x).round(MathContext(6, RoundingMode.HALF_EVEN))
    val exp10 = bd.precision() - bd.scale() - 1
    if (exp10 < -4 || exp10 >= 6) {
        val digits = bd.unscaledValue().abs().toString().trimEnd('0').ifEmpty { "0" }
        val mant = if (digits.length > 1) digits[0] + "." + digits.substring(1) else digits
        val sign = if (x < 0) "-" else ""
        val expSign = if (exp10 < 0) "-" else "+"
        return "$sign${mant}e$expSign${Math.abs(exp10).toString().padStart(2, '0')}"
    }
    return bd.stripTrailingZeros().toPlainString()
}

/** „*Sweetspot 84–97 % FTP (244–281 W), überlappt Z3/Z4*“ für die SS-Zeile der Zonentabelle. */
fun sweetSpotRangeText(sportProfile: Map<String, Any?>?, ftp: Any?): String {
    val ss = pyOr(asMap(sportProfile)["sweet_spot_pct"], DEFAULT_SWEET_SPOT_PCT)
    val l = Dyn.list(ss) ?: return ""
    if (l.size < 2) return ""
    val low = RPy.safeFloat(l[0]) ?: return ""
    val high = RPy.safeFloat(l[1]) ?: return ""
    var text = "*Sweetspot ${fmtG(low)}–${fmtG(high)} % FTP"
    if (Py.truthy(ftp)) {
        val f = Py.num(ftp)!!
        text += " (${Py.fixed(low * f / 100.0, 0)}–${Py.fixed(high * f / 100.0, 0)} W)"
    }
    return "$text, überlappt Z3/Z4*"
}

/** Gewicht eines Tages für Tabellen; an Wiegetagen mit Körperfett markiert. */
fun formatDayWeight(record: Map<String, Any?>?): String {
    val rec = record ?: emptyMap()
    val weight = rec["weight_kg"]
    if (!Py.truthy(weight)) return "-"
    val fat = rec["body_fat_pct"]
    val w = RPy.fixedAny(weight, 1)
    return if (Py.truthy(fat)) "$w kg (gewogen, KF ${RPy.fixedAny(fat, 1)} %)" else "$w kg"
}
