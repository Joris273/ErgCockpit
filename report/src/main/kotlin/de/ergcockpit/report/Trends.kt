package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py

// Trendauswertung über Zeitblöcke (intervals_analysis.py Zeilen 1123–1536).
// Die Funktionen rechnen Vergleiche vorab, damit die KI keine Mittelwerte im Kopf bilden muss.
// Typregeln wie in Python: max/min liefern das erste Element bei Gleichstand, sum() einer
// Ganzzahlliste bleibt ganzzahlig, `x or 0` macht falsy Werte zu 0 (ganzzahlig).

/** Python `max(a, b)`: [a], außer [b] ist größer (Typ und Gleichstand bleiben erhalten). */
internal fun pyMax(a: Any?, b: Any?): Any? = if ((Py.num(b) ?: Double.NEGATIVE_INFINITY) > (Py.num(a) ?: Double.NEGATIVE_INFINITY)) b else a

/** Python `min(a, b)`: [a], außer [b] ist kleiner. */
internal fun pyMin(a: Any?, b: Any?): Any? = if ((Py.num(b) ?: Double.POSITIVE_INFINITY) < (Py.num(a) ?: Double.POSITIVE_INFINITY)) b else a

/** Python `better(a, b)` mit `max` oder `min` je nach [isMax]. */
internal fun pyBetter(a: Any?, b: Any?, isMax: Boolean): Any? = if (isMax) pyMax(a, b) else pyMin(a, b)

/** Python `sum(values)`: ganzzahlig, wenn alle Elemente ganzzahlig sind, sonst Fließkomma. */
internal fun pySum(values: List<Any?>): Any? {
    if (values.all { it is Long }) return values.sumOf { it as Long }
    return values.map { Py.num(it) ?: 0.0 }.sumPy()
}

/** Python `x or 0`. */
internal fun orZero(v: Any?): Any? = if (Py.truthy(v)) v else 0L

/** Erster Eintrag mit dem kleinsten Wert (Python `min` über Liste). */
internal fun pyMinOfList(values: List<Any?>): Any? {
    if (values.isEmpty()) return null
    var best = values[0]
    for (v in values.drop(1)) if ((Py.num(v) ?: 0.0) < (Py.num(best) ?: 0.0)) best = v
    return best
}

/** Erster Eintrag mit dem größten Wert (Python `max` über Liste). */
internal fun pyMaxOfList(values: List<Any?>): Any? {
    if (values.isEmpty()) return null
    var best = values[0]
    for (v in values.drop(1)) if ((Py.num(v) ?: 0.0) > (Py.num(best) ?: 0.0)) best = v
    return best
}

/** Erstes Element mit maximalem [key] (Python `max(list, key=…)`). */
internal fun <T> pyMaxBy(list: List<T>, key: (T) -> Any?): T {
    var best = list[0]
    for (x in list.drop(1)) if ((Py.num(key(x)) ?: 0.0) > (Py.num(key(best)) ?: 0.0)) best = x
    return best
}

/** Wert eines Bereichs-Dicts oder Python-Tupels als Zahl, sonst 0.0 (für `abs(v)`). */
private fun absOf(v: Any?): Double = Math.abs(Py.num(v) ?: 0.0)

/** Bestwerte aus der Antwort von /activity/{id}/power-curve: {"5s": 900, ...}. */
fun powerCurveFromResponse(pc: Any?): LinkedHashMap<String, Any?> {
    val m = Dyn.obj(pc) ?: return LinkedHashMap()
    val secs = Dyn.list(m["secs"])
    val watts = Dyn.list(m["watts"])
    if (secs == null || watts == null) return LinkedHashMap()

    // Python dict(zip(secs, watts)): spätere Einträge überschreiben frühere; bool zählt als int.
    val lookup = HashMap<Double, Any?>()
    for (i in 0 until minOf(secs.size, watts.size)) {
        val key = pyNumIncBool(secs[i]) ?: continue
        lookup[key] = watts[i]
    }
    val out = LinkedHashMap<String, Any?>()
    for (d in POWER_CURVE_DURATIONS) {
        val v = lookup[d.toDouble()] ?: continue
        val asInt = if (v is Boolean) (if (v) 1L else 0L) else RPy.safeInt(v) ?: continue
        out[fmtDuration(d)] = asInt
    }
    return out
}

/** Monatsschlüssel "YYYY-MM" einer Aktivität; leer bei fehlendem Datum. */
fun monthOf(activity: Map<String, Any?>): String {
    val dateStr = Py.str(pyGet(activity, "date", "")).take(7)
    return if (dateStr.length == 7) dateStr else ""
}

/** Gruppiert Aktivitäten nach Monat, aufsteigend sortiert. */
fun groupByMonth(activities: List<Map<String, Any?>>?): LinkedHashMap<String, MutableList<Map<String, Any?>>> {
    val grouped = HashMap<String, MutableList<Map<String, Any?>>>()
    for (act in activities ?: emptyList()) {
        val key = monthOf(act)
        if (key.isNotEmpty()) grouped.getOrPut(key) { ArrayList() }.add(act)
    }
    val out = LinkedHashMap<String, MutableList<Map<String, Any?>>>()
    grouped.keys.sorted().forEach { out[it] = grouped.getValue(it) }
    return out
}

/** Mittelwert der gültigen Zahlen; null ohne Werte. */
internal fun mean(values: List<Any?>): Double? {
    val vals = values.filter { Py.isNum(it) }.map { Py.num(it)!! }
    return if (vals.isNotEmpty()) vals.sumPy() / vals.size else null
}

/** Stichproben-Standardabweichung; null bei weniger als zwei Werten. */
internal fun stdev(values: List<Any?>): Double? {
    val vals = values.filter { Py.isNum(it) }.map { Py.num(it)!! }
    if (vals.size < 2) return null
    val avg = vals.sumPy() / vals.size
    // (v - avg) ** 2 als Produkt: das ist die korrekt gerundete Quadratzahl, wie in Python.
    val acc = vals.map { (it - avg) * (it - avg) }.sumPy()
    return Math.sqrt(acc / (vals.size - 1))
}

/** Median (unempfindlich gegen Ausreißer); ungerade Anzahl → Originalwert, gerade → Mittel als Double. */
internal fun median(values: List<Any?>): Any? {
    val vals = values.filter { Py.isNum(it) }.sortedBy { Py.num(it)!! }
    if (vals.isEmpty()) return null
    val mid = vals.size / 2
    return if (vals.size % 2 == 1) vals[mid] else (Py.num(vals[mid - 1])!! + Py.num(vals[mid])!!) / 2.0
}

/** Filtert Entkopplungs-Artefakte heraus (siehe DECOUPLING_PLAUSIBLE_RANGE). */
fun plausibleDecoupling(values: List<Any?>): List<Any?> =
    values.filter { Py.isNum(it) && Math.abs(Py.num(it)!!) <= DECOUPLING_PLAUSIBLE_RANGE }

/** Vergleichbare Grundlagen-Einheit mit Leistungs- und Herzfrequenzdaten. */
fun isEnduranceSession(activity: Map<String, Any?>): Boolean {
    val sm = asMap(activity["session_metrics"])
    val duration = Py.num(orZero(sm["duration_sec"])) ?: 0.0
    val intensity = sm["intensity_factor"]
    // Ohne IF ist nicht belegt, dass es eine Grundlagen-Einheit war: nicht mitzählen.
    return duration >= ENDURANCE_MIN_DURATION_SEC &&
        Py.isNum(intensity) && Py.num(intensity)!! <= ENDURANCE_MAX_IF &&
        sm["efficiency_factor"] != null &&
        Py.truthy(sm["avg_hr"])
}

/**
 * Bestwerte je Monat plus Saison-Bestwert, getrennt nach Sport. Rad: höchste Leistung je Dauer;
 * Lauf: schnellste Pace je Dauer. `season_best_wkg` rechnet jede Einheit mit ihrem Tagesgewicht.
 */
fun buildMmpProgression(
    activities: List<Map<String, Any?>>?,
    weightKg: Any? = null,
    wellnessMap: Map<String, Any?>? = null,
): LinkedHashMap<String, Any?> {
    val cycling = linkedMapOf<String, Any?>(
        "months" to LinkedHashMap<String, Any?>(),
        "season_best" to LinkedHashMap<String, Any?>(),
        "season_best_wkg" to LinkedHashMap<String, Any?>(),
        "weight_kg" to weightKg,
    )
    val running = linkedMapOf<String, Any?>(
        "months" to LinkedHashMap<String, Any?>(),
        "season_best" to LinkedHashMap<String, Any?>(),
    )
    val result = linkedMapOf<String, Any?>("cycling" to cycling, "running" to running)

    val fallbackProfile: Map<String, Any?>? =
        if (Py.truthy(weightKg)) mapOf("cycling" to mapOf("weight_kg" to weightKg)) else null
    @Suppress("UNCHECKED_CAST")
    val bestWkg = cycling["season_best_wkg"] as MutableMap<String, Any?>
    for (act in activities ?: emptyList()) {
        if (act["sport"] == "running") continue
        val curve = asMap(asMap(act["deep_analysis"])["power_curve"])
        val weight = if (curve.isNotEmpty()) activityWeight(act, fallbackProfile, wellnessMap) else null
        if (!Py.truthy(weight)) continue
        for ((label, value) in curve) {
            val v = pyNumIncBool(value) ?: continue
            val wkg = RPy.round(v / Py.num(weight)!!, 2)
            bestWkg[label] = pyMax(bestWkg[label] ?: 0L, wkg)
        }
    }

    for ((month, monthActs) in groupByMonth(activities)) {
        for ((sport, curveKey, isMax) in listOf(
            Triple("cycling", "power_curve", true),
            Triple("running", "pace_curve", false),
        )) {
            val bests = LinkedHashMap<String, Any?>()
            var contributing = 0L
            for (act in monthActs) {
                if (act["sport"] != sport) continue
                val curve = asMap(asMap(act["deep_analysis"])[curveKey])
                if (curve.isEmpty()) continue
                contributing++
                for ((label, value) in curve) {
                    if (pyNumIncBool(value) == null) continue
                    val existing = if (bests.containsKey(label)) bests[label] else value
                    bests[label] = pyBetter(existing, value, isMax)
                }
            }
            if (bests.isNotEmpty()) {
                @Suppress("UNCHECKED_CAST")
                val sportMap = result[sport] as MutableMap<String, Any?>
                @Suppress("UNCHECKED_CAST")
                (sportMap["months"] as MutableMap<String, Any?>)[month] = linkedMapOf<String, Any?>("values" to bests, "sessions" to contributing)
                @Suppress("UNCHECKED_CAST")
                val season = sportMap["season_best"] as MutableMap<String, Any?>
                for ((label, value) in bests) {
                    val existing = if (season.containsKey(label)) season[label] else value
                    season[label] = pyBetter(existing, value, isMax)
                }
            }
        }
    }
    return result
}

/** Aerobe Effizienz, Entkopplung und HF-Erholung je Monat, nur über vergleichbare Grundlagen-Einheiten. */
fun buildEfficiencyTrend(activities: List<Map<String, Any?>>?): LinkedHashMap<String, Any?> {
    val trend = LinkedHashMap<String, Any?>()
    for ((month, monthActs) in groupByMonth(activities)) {
        for (sport in listOf("cycling", "running")) {
            val sessions = monthActs.filter { it["sport"] == sport && isEnduranceSession(it) }
            if (sessions.isEmpty()) continue
            val metrics = sessions.map { asMap(it["session_metrics"]) }

            // Entkopplung je Einheit einsammeln: Spanne und auffällige Fahrten bleiben nachvollziehbar.
            val perSession = sessions.zip(metrics).filter { it.second["aerobic_decoupling"] != null }
                .map { (a, m) -> arrayListOf<Any?>(m["aerobic_decoupling"], Py.str(pyGet(a, "date", "")).take(10), pyGet(a, "name", "Unbenannt")) }
            val usable = perSession.filter { absOf(it[0]) <= DECOUPLING_PLAUSIBLE_RANGE }
            val discarded = perSession.filter { absOf(it[0]) > DECOUPLING_PLAUSIBLE_RANGE }
            val notable = usable.filter { absOf(it[0]) >= DECOUPLING_NOTABLE_THRESHOLD }
                .sortedBy { -absOf(it[0]) }
            val values = usable.map { it[0] }

            @Suppress("UNCHECKED_CAST")
            val byMonth = trend.getOrPut(month) { LinkedHashMap<String, Any?>() } as MutableMap<String, Any?>
            byMonth[sport] = linkedMapOf<String, Any?>(
                "sessions" to sessions.size.toLong(),
                "efficiency_factor" to mean(metrics.map { it["efficiency_factor"] }),
                // Median als typischer Wert, robust gegen Artefakte; Spanne und Einzelnennungen daneben.
                "decoupling" to median(values),
                "decoupling_min" to (if (values.isNotEmpty()) pyMinOfList(values) else null),
                "decoupling_max" to (if (values.isNotEmpty()) pyMaxOfList(values) else null),
                "decoupling_sessions" to values.size.toLong(),
                "decoupling_notable" to notable,
                "decoupling_discarded" to discarded,
                "hrr" to median(metrics.map { it["heart_rate_recovery"] }),
                "avg_hr" to mean(metrics.map { it["avg_hr"] }),
            )
        }
    }
    return trend
}

/** Volumen und Belastung je Monat, ergänzt um Form-Werte vom letzten Wellness-Tag des Monats. */
fun buildLoadBalance(activities: List<Map<String, Any?>>?, wellnessMap: Map<String, Any?>? = null): LinkedHashMap<String, Any?> {
    val balance = LinkedHashMap<String, Any?>()
    for ((month, monthActs) in groupByMonth(activities)) {
        val metrics = monthActs.map { asMap(it["session_metrics"]) }
        val entry = LinkedHashMap<String, Any?>()
        entry["sessions"] = monthActs.size.toLong()
        entry["duration_sec"] = pySum(metrics.map { orZero(it["duration_sec"]) })
        entry["tss"] = pySum(metrics.map { orZero(it["training_stress_score"]) })
        entry["distance_m"] = pySum(metrics.map { orZero(it["distance_m"]) })
        entry["elevation_gain_m"] = pySum(metrics.map { orZero(it["elevation_gain_m"]) })
        entry["cycling_sessions"] = monthActs.count { it["sport"] == "cycling" }.toLong()
        entry["running_sessions"] = monthActs.count { it["sport"] == "running" }.toLong()

        // Form-Werte vom letzten Wellness-Tag des Monats.
        if (!wellnessMap.isNullOrEmpty()) {
            val days = wellnessMap.keys.filter { Py.str(it).take(7) == month && Dyn.obj(wellnessMap[it]) != null }.sorted()
            if (days.isNotEmpty()) {
                val formDays = days.filter { asMap(wellnessMap[it])["ctl_fitness"] != null }
                val last = asMap(wellnessMap[formDays.lastOrNull() ?: days.last()])
                entry["ctl_fitness"] = last["ctl_fitness"]
                entry["atl_fatigue"] = last["atl_fatigue"]
                entry["form_tsb"] = last["form_tsb"]
                entry["ramp_rate"] = mean(days.map { asMap(wellnessMap[it])["ramp_rate"] })
            }
        }
        balance[month] = entry
    }
    return balance
}

/** Sortiert Zonen-Labels natürlich (Z2 vor Z10). */
internal fun zoneSortKey(label: String): Pair<Long, String> {
    val digits = label.filter { it.isDigit() }
    return (if (digits.isNotEmpty()) digits.toLong() else 0L) to label
}

private fun sortedZoneMap(zones: Map<String, Long>): LinkedHashMap<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    zones.entries.sortedWith(compareBy<Map.Entry<String, Long>>({ zoneSortKey(it.key).first }, { it.key }))
        .forEach { out[it.key] = it.value }
    return out
}

/** Zeitanteile je Trainingszone und Polarisierungsindex, monatsweise. */
fun buildZoneDistribution(activities: List<Map<String, Any?>>?): LinkedHashMap<String, Any?> {
    val distribution = LinkedHashMap<String, Any?>()
    for ((month, monthActs) in groupByMonth(activities)) {
        val hrZones = LinkedHashMap<String, Long>()
        val powerZones = LinkedHashMap<String, Long>()
        for (act in monthActs) {
            val sm = asMap(act["session_metrics"])
            // „SS" überlappt mit Z3/Z4 und darf nicht in die Anteilsrechnung.
            for ((zoneId, secs) in exclusiveZoneTimes(asMap(sm["hr_zones_sec"]))) {
                val v = pyNumIncBool(secs) ?: continue
                hrZones[zoneId] = (hrZones[zoneId] ?: 0L) + v.toLong()
            }
            if (act["sport"] == "cycling") {
                for ((zoneId, secs) in exclusiveZoneTimes(asMap(sm["power_zones_sec"]))) {
                    val v = pyNumIncBool(secs) ?: continue
                    powerZones[zoneId] = (powerZones[zoneId] ?: 0L) + v.toLong()
                }
            }
        }
        if (hrZones.isEmpty() && powerZones.isEmpty()) continue

        val three = threeZoneSplit(powerZones)
        // Aus den summierten Leistungszonen des Monats, nicht als Mittel der Einzelwerte.
        distribution[month] = linkedMapOf<String, Any?>(
            "hr_zones_sec" to sortedZoneMap(hrZones),
            "power_zones_sec" to sortedZoneMap(powerZones),
            "polarization_index" to three?.let { polarizationIndex(it[0], it[1], it[2]) },
            "power_three_zone_pct" to three,
        )
    }
    return distribution
}

/** Leistungszonen → Anteile im 3-Zonen-Modell (Z1+Z2 / Z3+Z4 / Z5–Z7) in Prozent; null ohne Zeit. */
fun threeZoneSplit(powerZonesSec: Map<String, Any?>?): List<Double>? {
    val zones = LinkedHashMap<String, Double>()
    for ((k, v) in powerZonesSec ?: emptyMap()) {
        val key = k.uppercase()
        if (Py.isNum(v) && key != "SS") zones[key] = Py.num(v)!!
    }
    val total = zones.values.sumPy()
    if (total <= 0) return null
    val low = (zones["Z1"] ?: 0.0) + (zones["Z2"] ?: 0.0)
    val mid = (zones["Z3"] ?: 0.0) + (zones["Z4"] ?: 0.0)
    val high = total - low - mid
    return listOf(low / total * 100.0, mid / total * 100.0, high / total * 100.0)
}

/** Polarisationsindex nach Treff et al. 2019: PI = log10(Z1/Z2 × Z3 × 100) mit Zeitanteilen als Bruch. */
fun polarizationIndex(lowPct: Double, midPct: Double, highPct: Double): Double {
    val f1 = lowPct / 100.0
    var f2 = midPct / 100.0
    val f3 = highPct / 100.0
    if (f3 <= 0 || f1 <= 0) return 0.0
    if (f2 <= 0) f2 = 0.01
    return RPy.round(Math.log10(f1 / f2 * f3 * 100.0), 2)
}

/**
 * Wählt Anker-Einheiten, an denen sich die Historie festmachen lässt: höchste Belastung,
 * bester 20-Minuten-Wert (nur Rad), längste Einheit, beste aerobe Effizienz, dann Auffüllen.
 */
fun selectKeySessions(activities: List<Map<String, Any?>>?, limit: Int = 8): List<LinkedHashMap<String, Any?>> {
    val candidates = activities ?: emptyList()
    if (candidates.isEmpty()) return emptyList()

    fun metric(act: Map<String, Any?>, key: String): Any? = asMap(act["session_metrics"])[key]
    fun best20min(act: Map<String, Any?>): Any? {
        // Lauf-Leistung liegt in einer ganz anderen Größenordnung und ist nicht vergleichbar.
        if (act["sport"] == "running") return null
        return asMap(asMap(act["deep_analysis"])["power_curve"])["20min"]
    }

    val picks = ArrayList<LinkedHashMap<String, Any?>>()
    val seen = HashMap<Any?, LinkedHashMap<String, Any?>>()

    fun add(act: Map<String, Any?>, reason: String, detail: String) {
        if (act.isEmpty()) return
        val actId = act["id"]
        if (seen.containsKey(actId)) {
            // Gewinnt eine Einheit mehrere Kategorien, werden die Begründungen ergänzt.
            val existing = seen.getValue(actId)
            val existingReason = existing["reason"] as String
            if (!existingReason.contains(reason)) {
                existing["reason"] = "$existingReason · $reason"
                existing["detail"] = "${existing["detail"]} · $detail"
            }
            return
        }
        val entry = linkedMapOf<String, Any?>(
            "id" to actId,
            "date" to Py.str(pyGet(act, "date", "")).take(10),
            "name" to pyGet(act, "name", "Unbenannt"),
            "sport" to pyGet(act, "sport", "cycling"),
            "reason" to reason,
            "detail" to detail,
        )
        seen[actId] = entry
        picks.add(entry)
    }

    val byTss = candidates.filter { Py.truthy(metric(it, "training_stress_score")) }
    if (byTss.isNotEmpty()) {
        val top = pyMaxBy(byTss) { metric(it, "training_stress_score") }
        add(top, "Höchste Belastung", "TSS ${Py.str(metric(top, "training_stress_score"))}")
    }

    val by20 = candidates.filter { Py.truthy(best20min(it)) }
    if (by20.isNotEmpty()) {
        val top = pyMaxBy(by20) { best20min(it) }
        add(top, "Bester 20-Minuten-Wert", "${Py.str(best20min(top))} W")
    }

    val byDuration = candidates.filter { Py.truthy(metric(it, "duration_sec")) }
    if (byDuration.isNotEmpty()) {
        val top = pyMaxBy(byDuration) { metric(it, "duration_sec") }
        add(top, "Längste Einheit", RPy.formatDuration(metric(top, "duration_sec")))
    }

    val byEf = candidates.filter { isEnduranceSession(it) }
    if (byEf.isNotEmpty()) {
        val top = pyMaxBy(byEf) { metric(it, "efficiency_factor") }
        add(top, "Beste aerobe Effizienz", "EF ${RPy.fixedAny(metric(top, "efficiency_factor"), 2)}")
    }

    // Auffüllen mit den belastungsstärksten Einheiten; bereits ausgewählte werden übersprungen.
    for (act in byTss.sortedByDescending { Py.num(metric(it, "training_stress_score"))!! }) {
        if (picks.size >= limit) break
        if (seen.containsKey(act["id"])) continue
        add(act, "Hohe Belastung", "TSS ${Py.str(metric(act, "training_stress_score"))}")
    }
    return picks.take(limit)
}
