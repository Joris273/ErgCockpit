package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.MutableObj
import de.ergcockpit.dyn.Obj
import de.ergcockpit.dyn.Py
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Schein-Analyse: Flags und Kennzahlen wie in der Python-Testanalyse (`make_golden.py`). */
internal object StubAnalysis : AnalysisPort {
    override val deepDoneFlag = "deep_complete"
    override val deepMissingFlag = "deep_missing"
    override val seriesProfileKey = "series_profile"
    override val seriesProfilePoints = 60
    override val detailWeeksOptions = listOf(8, 12, 16)
    override val detailWeeksDefault = 12

    private val streamKeys = listOf(
        "pacing_segments", "detected_efforts", "power_distribution",
        "pace_distribution", "power_timeseries", "pace_timeseries", "series_profile",
    )

    override fun sportOf(activityType: Any?): String = PlanAnalysis.sportOf(activityType)

    override fun hasFullDepth(act: Any?): Boolean {
        val m = Dyn.obj(act) ?: return false
        if (Py.truthy(m[deepMissingFlag])) return false
        if (Py.truthy(m[deepDoneFlag])) return true
        val deep: Obj = Dyn.obj(m["deep_analysis"]) ?: emptyMap()
        return streamKeys.any { deep.containsKey(it) }
    }

    override fun condenseSeries(series: List<Any?>, maxPoints: Int): List<Any?> =
        listOf(linkedMapOf<String, Any?>("n" to series.size.toLong(), "mp" to maxPoints.toLong()))

    private fun ids(items: List<Any?>): String = items.joinToString(",") { Py.str(Dyn.obj(it)?.get("id")) }

    override fun buildQuickMarkdown(
        activities: List<Any?>, profile: Obj?, wellnessMap: Obj?, historyActivities: List<Any?>?, referenceDays: Int,
    ): String = "QUICK ids=${ids(activities)} hist=${historyActivities.orEmpty().size} " +
        "ref=$referenceDays well=${wellnessMap.orEmpty().size}"

    override fun buildHistoryMarkdown(activities: List<Any?>, profile: Obj?, wellnessMap: Obj?): String =
        "HIST n=${activities.size} ids=${ids(activities)} well=${wellnessMap.orEmpty().size}"

    override fun buildDetailMarkdown(
        activities: List<Any?>, profile: Obj?, wellnessMap: Obj?, historyActivities: List<Any?>?,
        referenceDays: Int, title: String, scopeNote: String,
    ): String = "DETAIL n=${activities.size} ids=${ids(activities)} title=$title scope=$scopeNote " +
        "hist=${historyActivities.orEmpty().size} ref=$referenceDays"
}

/** Schein-API: liefert die Antworten aus der Konfiguration und protokolliert Aufrufe. */
internal class StubApi(private val cfg: Obj) : IcuApiPort {
    override var wellnessError: String? = null
    val wellnessCalls = ArrayList<Any?>()
    val curveCalls = ArrayList<Any?>()

    private fun strList(key: String): Set<String> =
        (cfg[key] as? List<*>).orEmpty().map { Py.str(it) }.toSet()

    override fun fetchActivitiesSince(athleteId: String, daysBack: Int): List<Any?> =
        (Dyn.deepCopy(cfg["activities"]) as? List<Any?>) ?: emptyList()

    override fun fetchWellnessMap(athleteId: String, oldestDate: String, newestDate: String): Obj {
        wellnessCalls.add(listOf(oldestDate, newestDate))
        wellnessError = cfg["wellness_error"] as? String
        return (Dyn.deepCopy(cfg["wellness"]) as? Obj) ?: LinkedHashMap()
    }

    override fun fetchPlannedEvents(
        athleteId: String, oldestDate: String, newestDate: String, logCb: ((String) -> Unit)?,
    ): List<Any?> = (Dyn.deepCopy(cfg["events"]) as? List<Any?>) ?: emptyList()

    override fun processSingleActivity(act: Obj, wellnessMap: Obj, doDeep: Boolean, profile: Obj?): Obj {
        val aid = Py.str(act["id"])
        if (aid in strList("fail_ids")) throw RuntimeException("boom $aid")
        val res = LinkedHashMap(Dyn.deepCopy(act) as Obj)
        res["deep_analysis"] = Dyn.deepCopy(act["stub_deep"] ?: LinkedHashMap<String, Any?>())
        val day = PyText.prefix(Py.str(act["start_date_local"] ?: ""), 10)
        if (wellnessMap.isNotEmpty() && wellnessMap.containsKey(day)) {
            res["wellness"] = Dyn.deepCopy(wellnessMap[day])
        }
        if (aid in strList("missing_deep_ids")) {
            res[StubAnalysis.deepMissingFlag] = true
        } else {
            res[StubAnalysis.deepDoneFlag] = true
        }
        return res
    }

    override fun fetchPowerCurveOnly(actId: Any?): Obj {
        curveCalls.add(actId)
        val aid = Py.str(actId)
        if (aid in strList("curve_errors")) throw RuntimeException("netz")
        if (aid in strList("curve_none")) return LinkedHashMap()
        val curves = Dyn.obj(cfg["curves"]) ?: emptyMap()
        if (curves.containsKey(aid)) return (Dyn.deepCopy(curves[aid]) as? Obj) ?: LinkedHashMap()
        return linkedMapOf<String, Any?>("5s" to 300L)
    }
}

/** Protokoll der Rückrufe: Abbruch, Status, Speichern (wie `Recorder` in `make_golden.py`). */
internal class Recorder(behaviour: Obj) {
    private val cancelAfter: Long? = behaviour["cancel_after"] as? Long
    private val saveFail: Set<Long> = (behaviour["save_fail_calls"] as? List<*>).orEmpty()
        .map { (it as Number).toLong() }.toSet()
    var cancelCalls = 0L
    val statusLog = ArrayList<Any?>()
    val saves = ArrayList<Any?>()

    fun shouldCancel(): Boolean {
        cancelCalls++
        return cancelAfter != null && cancelCalls > cancelAfter
    }

    fun status(progress: Double, text: String) {
        statusLog.add(listOf(progress, text))
    }

    fun save(cache: MutableObj): Boolean? {
        val index = saves.size + 1L
        val ok = index !in saveFail
        saves.add(listOf(((cache["activities"] as? List<*>)?.size ?: 0).toLong(), ok))
        return if (ok) null else false
    }
}

class ExportSupportGoldenTest {

    private val support = ExportSupport(StubAnalysis)

    private fun int(v: Any?): Int = (v as Number).toInt()
    private fun optInt(v: Any?): Int? = (v as? Number)?.toInt()
    private fun str(v: Any?): String = v as String
    private fun list(v: Any?): MutableList<Any?> = (Golden.revive(v) as? List<*>)?.toMutableList() ?: mutableListOf()

    @Suppress("UNCHECKED_CAST")
    private fun obj(v: Any?): MutableObj? = (Golden.revive(v) as? MutableMap<*, *>) as MutableObj?
    private fun day(v: Any?): LocalDate = LocalDate.parse(str(v))

    @Test
    fun `reine Funktionen und Abläufe sind gleich zur Python-Fassung`() {
        val cases = Golden.load("export_cases.json") as List<*>
        for (raw in cases) {
            val case = Dyn.obj(raw)!!
            val name = case["name"] as String
            val input = Dyn.obj(case["input"])!!
            val actual = run(case["fn"] as String, input, name)
            Golden.assertSameValue(name, case["expected"], actual)
        }
    }

    private fun run(fn: String, input: Obj, name: String): Any? = when (fn) {
        "needs_power_curve" -> support.needsPowerCurve(Golden.revive(input["act"]))
        "strip_timeseries" -> support.stripTimeseries(obj(input["activity"])!!)
        "migrate_cache" -> {
            val cache = obj(input["cache"])!!
            val changed = support.migrateCache(cache)
            linkedMapOf<String, Any?>("changed" to changed, "cache" to cache)
        }
        "select_recent_window" -> support.selectRecentWindow(list(input["activities"]), int(input["days"]), day(input["today"]))
        "select_backfill_activities" -> support.selectBackfillActivities(
            list(input["activities"]), list(input["cached"]),
            input["exclude_ids"]?.let { list(it) }, optInt(input["limit"]),
        )
        "remove_deleted_in_window" -> {
            val (kept, removed) = support.removeDeletedInWindow(list(input["cached"]), list(input["api"]), str(input["first_day"]))
            linkedMapOf<String, Any?>("kept" to kept, "removed" to removed)
        }
        "select_new_activities" -> support.selectNewActivities(list(input["activities"]), list(input["cached"]), optInt(input["limit"]))
        "normalize_plan_days" -> support.normalizePlanDays(input["value"])
        "plan_window" -> support.planWindow(input["days"], day(input["today"])).let { listOf(it.first, it.second) }
        "normalize_detail_weeks" -> support.normalizeDetailWeeks(input["value"])
        "select_detail_window" -> support.selectDetailWindow(list(input["cached"]), input["weeks"], day(input["today"]))
        "select_date_range" -> support.selectDateRange(list(input["activities"]), str(input["first"]), str(input["last"]))
        "find_possible_duplicates" -> support.findPossibleDuplicates(list(input["activities"]), int(input["window_sec"]))
        "upsert_cache_activities" -> support.upsertCacheActivities(list(input["cache"]), list(input["new"]))
        "backfill_power_curves" -> runBackfill(input)
        "process_full_depth" -> runProcess(input)
        "run_one_click" -> runOneClick(input)
        "export_training_plan" -> runExportPlan(input)
        else -> throw AssertionError("Unbekannte Funktion $fn bei $name")
    }

    private fun runBackfill(input: Obj): Obj {
        val beh = Dyn.obj(input["behaviour"]) ?: emptyMap()
        val cache = obj(input["cache"])!!
        val api = StubApi(beh)
        val rec = Recorder(beh)
        val statusTexts = ArrayList<Any?>()
        val sleeps = ArrayList<Any?>()
        val filled = support.backfillPowerCurves(
            fetchCurve = { id -> api.fetchPowerCurveOnly(id) },
            cacheData = cache,
            shouldCancel = { rec.shouldCancel() },
            statusCb = { text -> statusTexts.add(listOf(text)) },
            saveCb = { c -> rec.save(c) },
            limit = int(input["limit"]),
            throttle = (input["throttle"] as Number).toDouble(),
            sleep = { ms -> sleeps.add(ms) },
        )
        return linkedMapOf<String, Any?>(
            "filled" to filled.toLong(),
            "cache" to cache,
            "status" to statusTexts,
            "saves" to rec.saves,
            "sleeps" to sleeps,
            "curve_calls" to api.curveCalls,
            "cancel_calls" to rec.cancelCalls,
        )
    }

    private fun runProcess(input: Obj): Obj {
        val beh = Dyn.obj(input["behaviour"]) ?: emptyMap()
        val api = StubApi(beh)
        val rec = Recorder(beh)
        val sleeps = ArrayList<Any?>()
        val cache: MutableObj = linkedMapOf<String, Any?>("activities" to ArrayList<Any?>())
        val result = support.processFullDepth(
            api = api,
            activities = list(input["activities"]),
            wellnessMap = obj(input["wellness"]) ?: LinkedHashMap(),
            profile = obj(input["profile"]),
            cacheData = cache,
            shouldCancel = { rec.shouldCancel() },
            statusCb = { p, text -> rec.status(p, text) },
            saveCb = { c -> rec.save(c) },
            progress = 0.15 to 0.4,
            label = "Analysiere",
            keepFull = input["keep_full"] == true,
            throttle = (input["throttle"] as Number).toDouble(),
            sleep = { ms -> sleeps.add(ms) },
        )
        return linkedMapOf<String, Any?>(
            "result" to result.toObj(),
            "cache" to cache,
            "status" to rec.statusLog,
            "saves" to rec.saves,
            "sleeps" to sleeps,
            "cancel_calls" to rec.cancelCalls,
        )
    }

    private fun runOneClick(input: Obj): Obj {
        val beh = Dyn.obj(input["behaviour"]) ?: emptyMap()
        val cfg = LinkedHashMap<String, Any?>(beh)
        cfg["activities"] = input["activities"]
        cfg["wellness"] = input["wellness"]
        if (input.containsKey("wellness_error")) cfg["wellness_error"] = input["wellness_error"]
        val api = StubApi(cfg)
        val rec = Recorder(beh)
        val sleeps = ArrayList<Any?>()
        val cache = obj(input["cache"])!!
        val result = support.runOneClick(
            api = api,
            athleteId = str(input["athlete_id"]),
            profile = obj(input["profile"]),
            cacheData = cache,
            includeWellness = input["include_wellness"] != false,
            detailWeeks = input["detail_weeks"] ?: 12L,
            shouldCancel = { rec.shouldCancel() },
            statusCb = { p, text -> rec.status(p, text) },
            saveCb = { c -> rec.save(c) },
            today = day(input["today"]),
            throttle = 0.25,
            sleep = { ms -> sleeps.add(ms) },
        )
        return linkedMapOf<String, Any?>(
            "result" to result,
            "cache" to cache,
            "status" to rec.statusLog,
            "saves" to rec.saves,
            "sleeps" to sleeps,
            "wellness_calls" to api.wellnessCalls,
            "curve_calls" to api.curveCalls,
            "cancel_calls" to rec.cancelCalls,
        )
    }

    private fun runExportPlan(input: Obj): Obj {
        val api = StubApi(linkedMapOf<String, Any?>("events" to input["events"]))
        val (markdown, count) = support.exportTrainingPlan(
            api = api,
            athleteId = "42",
            profile = obj(input["profile"]),
            days = input["days"],
            today = day(input["today"]),
            logCb = null,
            generatedAt = LocalDateTime.of(2026, 12, 15, 9, 30),
        )
        return linkedMapOf<String, Any?>("markdown" to markdown, "count" to count.toLong())
    }
}
