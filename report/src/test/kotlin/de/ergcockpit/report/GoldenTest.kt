package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Vergleicht die Kotlin-Ausgaben exakt mit den Referenzen aus intervals_analysis.py
 * (erzeugt durch tools/make_golden.py, Eingaben und Ausgaben synthetisch, Zeit eingefroren).
 */
class GoldenTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 12, 15, 10, 0, 0)
    private val today: LocalDate = LocalDate.of(2026, 12, 15)

    private fun resource(name: String): String =
        GoldenTest::class.java.getResourceAsStream("/golden/$name")!!.use { it.readBytes().toString(Charsets.UTF_8) }

    @Suppress("UNCHECKED_CAST")
    private fun fully(): Triple<List<Map<String, Any?>>, Map<String, Any?>, Map<String, Any?>> {
        val root = Dyn.obj(Dyn.parse(resource("fully.json")))!!
        return Triple(
            Dyn.list(root["activities"])!!.map { withZoneBounds(Dyn.obj(it)!!) },
            Dyn.obj(root["profile"])!!,
            Dyn.obj(root["wellness"])!!,
        )
    }

    /**
     * Python-Tupel (Zonengrenzen) sind im JSON zu Listen geworden. Das Datenmodell führt Zonengrenzen
     * als [ZoneBound], deshalb werden sie hier zurückgewandelt; sonst entfernte das Bereinigen
     * das fehlende Namens-`None` aus der Liste.
     */
    private fun withZoneBounds(act: Map<String, Any?>): Map<String, Any?> {
        val bounds = Dyn.obj(act["zone_bounds"]) ?: return act
        val converted = LinkedHashMap(act)
        converted["zone_bounds"] = LinkedHashMap<String, Any?>().also { out ->
            for ((sport, zones) in bounds) out[sport] = zoneBoundsOf(zones)
        }
        return converted
    }

    // ---------- Markdown: zeichengenau ----------

    @Test
    fun quickMarkdownIsCharacterIdentical() {
        val (acts, profile, wellness) = fully()
        val actual = Analysis.buildQuickMarkdown(acts, profile, wellness, acts, 90, now)
        assertMarkdownEqual(resource("quick.md"), actual)
    }

    @Test
    fun historyMarkdownIsCharacterIdentical() {
        val (acts, profile, wellness) = fully()
        val actual = Analysis.buildHistoryMarkdown(acts, profile, wellness, 60)
        assertMarkdownEqual(resource("history.md"), actual)
    }

    @Test
    fun detailMarkdownIsCharacterIdentical() {
        val (acts, profile, wellness) = fully()
        val actual = Analysis.buildDetailMarkdown(
            acts, profile, wellness, acts, 90, "Detailarchiv", "Synthetischer Testzeitraum", now,
        )
        assertMarkdownEqual(resource("detail.md"), actual)
    }

    // ---------- JSON-Export: Wert- und Typgleichheit ----------

    @Test
    fun finalJsonQuickMatchesPython() {
        val (acts, profile, wellness) = fully()
        val actual = Analysis.buildFinalJson(acts, profile, wellness, "quick", 30, now)
        assertExact(Dyn.parse(resource("final_quick.json")), actual)
    }

    @Test
    fun finalJsonHistoryMatchesPython() {
        val (acts, profile, wellness) = fully()
        val actual = Analysis.buildFinalJson(acts, profile, wellness, "history", 30, now)
        assertExact(Dyn.parse(resource("final_history.json")), actual)
    }

    // ---------- Rechenfälle: data-driven aus cases.json ----------

    @Test
    fun calculationCasesMatchPython() {
        @Suppress("UNCHECKED_CAST")
        val cases = Dyn.list(Dyn.parse(resource("cases.json")))!!
        val failures = ArrayList<String>()
        for ((index, raw) in cases.withIndex()) {
            val case = Dyn.obj(raw)!!
            val fn = case["fn"] as String
            val args = Dyn.list(case["args"])!!
            val expected = Dyn.parse(case["expected"] as String)
            val actual = try {
                normalize(Calls.call(fn, args))
            } catch (e: Exception) {
                failures.add("#$index $fn: Ausnahme ${e::class.simpleName}: ${e.message}")
                continue
            }
            val diff = exactDiff(expected, actual)
            if (diff != null) failures.add("#$index $fn: $diff")
        }
        assertEquals("Abweichungen bei Rechenfällen:\n" + failures.joinToString("\n"), emptyList<String>(), failures)
    }

    // ---------- Vergleichswerkzeuge ----------

    /** Zeilenweiser Vergleich; meldet die erste abweichende Zeile samt Inhalt. */
    private fun assertMarkdownEqual(expected: String, actual: String) {
        if (expected == actual) return
        val exp = expected.split("\n")
        val act = actual.split("\n")
        val n = minOf(exp.size, act.size)
        var line = 0
        while (line < n && exp[line] == act[line]) line++
        val expLine = exp.getOrNull(line) ?: "<Ende>"
        val actLine = act.getOrNull(line) ?: "<Ende>"
        throw AssertionError(
            "Markdown weicht ab in Zeile ${line + 1} (erwartet ${exp.size} Zeilen, war ${act.size}):\n" +
                "  erwartet: $expLine\n  war:      $actLine",
        )
    }

    private fun assertExact(expected: Any?, actual: Any?) {
        val diff = exactDiff(expected, actual)
        if (diff != null) throw AssertionError(diff)
    }

    /** null wenn identisch (Schlüssel, Reihenfolge, Typ und Wert), sonst die erste Abweichung. */
    private fun exactDiff(expected: Any?, actual: Any?, path: String = "$"): String? {
        if (expected is Map<*, *>) {
            if (actual !is Map<*, *>) return "$path: erwartet Objekt, war ${typeOf(actual)}"
            if (expected.keys.toList() != actual.keys.toList()) {
                return "$path: Schlüssel erwartet ${expected.keys}, war ${actual.keys}"
            }
            for (key in expected.keys) {
                exactDiff(expected[key], actual[key], "$path.$key")?.let { return it }
            }
            return null
        }
        if (expected is List<*>) {
            if (actual !is List<*>) return "$path: erwartet Liste, war ${typeOf(actual)}"
            if (expected.size != actual.size) return "$path: Länge erwartet ${expected.size}, war ${actual.size}"
            for (i in expected.indices) {
                exactDiff(expected[i], actual[i], "$path[$i]")?.let { return it }
            }
            return null
        }
        if (expected == actual && typeOf(expected) == typeOf(actual)) return null
        return "$path: erwartet ${show(expected)} (${typeOf(expected)}), war ${show(actual)} (${typeOf(actual)})"
    }

    private fun typeOf(v: Any?): String = if (v == null) "null" else v::class.simpleName ?: "?"

    private fun show(v: Any?): String = if (v is String) "\"$v\"" else v.toString()

    /**
     * Bringt Python-Tupel (ZoneBound) in die JSON-Form [low, high, name], die Python beim
     * Schreiben der Referenz erzeugt. Zahlentypen bleiben unverändert, damit Long/Double geprüft wird.
     */
    private fun normalize(v: Any?): Any? = when (v) {
        is ZoneBound -> arrayListOf(v.low, v.high, v.name)
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { out -> for ((k, x) in v) out[k as String] = normalize(x) }
        is List<*> -> ArrayList<Any?>(v.size).also { out -> for (x in v) out.add(normalize(x)) }
        else -> v
    }
}

/** Wandelt JSON-Argumente der Referenz in die Kotlin-Signaturen der Fassade um. */
@Suppress("UNCHECKED_CAST")
internal object Calls {
    private fun lst(x: Any?): List<Any?>? = x as List<Any?>?
    private fun mp(x: Any?): Map<String, Any?>? = x as Map<String, Any?>?
    private fun mps(x: Any?): List<Map<String, Any?>>? = x as List<Map<String, Any?>>?
    private fun dbl(x: Any?): Double? = (x as Number?)?.toDouble()
    private fun asInt(x: Any?): Int = (x as Number).toInt()
    private fun bounds(x: Any?): Map<String, ZoneBound>? = (x as Map<String, Any?>?)?.mapValues { (_, v) ->
        val t = v as List<Any?>
        ZoneBound((t[0] as Number).toDouble(), (t[1] as Number?)?.toDouble(), t[2] as String?)
    }

    fun call(fn: String, a: List<Any?>): Any? = when (fn) {
        "compute_power_curve" -> Analysis.computePowerCurve(lst(a[0])!!)
        "compute_coasting_stats" -> Analysis.computeCoastingStats(lst(a[0])!!)
        "calculate_normalized_power" -> Analysis.calculateNormalizedPower(lst(a[0])!!)
        "compute_pacing_segments" -> Analysis.computePacingSegments(lst(a[0]), lst(a[1]), lst(a[2]))
        "detect_efforts" -> Analysis.detectEfforts(lst(a[0])!!, lst(a[1]), dbl(a[2]), lst(a.getOrNull(3)))
        "downsample_series" -> Analysis.downsampleSeries(lst(a[0])!!, lst(a[1]))
        "power_histogram" -> Analysis.powerHistogram(lst(a[0])!!)
        "detect_pace_efforts" -> Analysis.detectPaceEfforts(lst(a[0])!!, lst(a[1]), dbl(a[2]))
        "compute_pace_curve" -> Analysis.computePaceCurve(lst(a[0])!!)
        "downsample_pace_series" -> Analysis.downsamplePaceSeries(lst(a[0])!!, lst(a[1]))
        "pace_histogram" -> Analysis.paceHistogram(lst(a[0])!!)
        "speed_to_pace" -> Analysis.speedToPace(a[0])
        "format_duration" -> Analysis.formatDuration(a[0])
        "format_time_offset" -> Analysis.formatTimeOffset(a[0])
        "fmt_number" -> Analysis.fmtNumber(
            a[0], (a.getOrNull(1) as String?) ?: ".1f", (a.getOrNull(2) as String?) ?: "", (a.getOrNull(3) as String?) ?: "-",
        )
        "parse_zone_times" -> Analysis.parseZoneTimes(a[0])
        "parse_zone_definitions" -> Analysis.parseZoneDefinitions(a[0], a.getOrNull(1), dbl(a.getOrNull(2)))
        "zone_bounds_from_activity" -> Analysis.zoneBoundsFromActivity(mp(a[0])!!)
        "format_zone_range" -> Analysis.formatZoneRange(bounds(a[0]), a[1] as String, (a.getOrNull(2) as String?) ?: "W")
        "zone_label" -> Analysis.zoneLabel(bounds(a[0]), a[1] as String)
        "extract_wellness" -> Analysis.extractWellness(mp(a[0])!!)
        "summarize_body_metrics" -> Analysis.summarizeBodyMetrics(mp(a[0]), LocalDate.of(2026, 12, 15))
        "aggregate_wellness_monthly" -> Analysis.aggregateWellnessMonthly(mp(a[0]))
        "detect_wellness_anomalies" -> Analysis.detectWellnessAnomalies(mp(a[0]))
        "hrv_trend_phases" -> Analysis.hrvTrendPhases(mp(a[0]))
        "wellness_baseline" -> Analysis.wellnessBaseline(mp(a[0]), a[1] as String?, (a.getOrNull(2) as String?) ?: "hrv")
        "condense_series" -> Analysis.condenseSeries(mps(a[0]), asInt(a[1]))
        "classify_effort" -> Analysis.classifyEffort(mp(a[0])!!, dbl(a.getOrNull(1)), dbl(a.getOrNull(2)), mp(a.getOrNull(3)))
        "activity_ftp" -> Analysis.activityFtp(mp(a[0]), mp(a[1]))
        "activity_weight" -> Analysis.activityWeight(mp(a[0]), mp(a[1]), mp(a[2]))
        "filter_work_intervals" -> Analysis.filterWorkIntervals(mps(a[0]), asInt(a[1]))
        "three_zone_split" -> Analysis.threeZoneSplit(mp(a[0]))
        "polarization_index" -> Analysis.polarizationIndex(dbl(a[0])!!, dbl(a[1])!!, dbl(a[2])!!)
        "power_curve_from_response" -> Analysis.powerCurveFromResponse(a[0])
        "is_endurance_session" -> Analysis.isEnduranceSession(mp(a[0])!!)
        "has_full_depth" -> Analysis.hasFullDepth(a[0])
        "build_mmp_progression" -> Analysis.buildMmpProgression(mps(a[0]), a[1], mp(a[2]))
        "build_efficiency_trend" -> Analysis.buildEfficiencyTrend(mps(a[0]))
        "build_load_balance" -> Analysis.buildLoadBalance(mps(a[0]), mp(a[1]))
        "build_zone_distribution" -> Analysis.buildZoneDistribution(mps(a[0]))
        "select_key_sessions" -> Analysis.selectKeySessions(mps(a[0]), asInt(a[1]))
        "build_reference_context" -> Analysis.buildReferenceContext(mp(a[0]), mps(a[1]), asInt(a[2]))
        "build_weight_progression" -> Analysis.buildWeightProgression(mps(a[0]), mp(a[1]))
        "form_before" -> Analysis.formBefore(mp(a[0])!!, mp(a[1]))
        "wellness_scale_text" -> Analysis.wellnessScaleText(a[0] as String, a[1])
        "sweet_spot_range_text" -> Analysis.sweetSpotRangeText(mp(a[0]), a[1])
        "fmt_pace" -> fmtPace(a[0])
        "fmt_day_weight" -> formatDayWeight(mp(a[0]))
        "optimize_activity_for_history" -> Analysis.optimizeActivityForHistory(mp(a[0])!!, a[1] as Boolean)
        "sport_of" -> Analysis.sportOf(a[0])
        "summarize_hrv_streams" -> Analysis.summarizeHrvStreams(a[0])
        "derived_torque" -> derivedTorque(a[0], a[1])
        "wants_hrv_streams" -> Analysis.wantsHrvStreams(mp(a[0]))
        "extract_metrics" -> Analysis.extractMetrics(mp(a[0])!!, mp(a[1])!!, lst(a[2]), mp(a[3]), mp(a[4]), mp(a[5]), mp(a[6]))
        else -> throw IllegalArgumentException("unbekannte Referenzfunktion: $fn")
    }
}
