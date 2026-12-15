package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.MutableObj
import de.ergcockpit.dyn.Obj
import de.ergcockpit.dyn.Py
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Ergebnis von [ExportSupport.processFullDepth] (Python: dict mit `full`, `done`, …). */
data class FullDepthResult(
    val full: MutableList<Any?>,
    val done: Long,
    val skipped: Long,
    val incomplete: Long,
    val cancelled: Boolean,
    val saveFailed: Boolean,
) {
    fun toObj(): MutableObj = linkedMapOf<String, Any?>(
        "full" to full,
        "done" to done,
        "skipped" to skipped,
        "incomplete" to incomplete,
        "cancelled" to cancelled,
        "save_failed" to saveFailed,
    )
}

/**
 * Auswahl, Cache-Pflege und Ablaufsteuerung des Exports „Nach dem Training" und des
 * Trainingsplans (Port von `export_support.py`). Die Analyse liefert [analysis], die
 * Intervals.icu-Aufrufe liefert der übergebene [IcuApiPort].
 *
 * Konventionen: Objekte sind [MutableObj] (Einfügereihenfolge wie in Python), Zähler
 * sind [Long]. `sleep` erhält Millisekunden (Python: Sekunden × 1000, gerundet).
 * `saveCb` liefert `false` bei fehlgeschlagenem Speichern, sonst null oder true.
 */
class ExportSupport(private val analysis: AnalysisPort) {

    companion object {
        /** Pause zwischen zwei Anfragen in Sekunden. */
        const val THROTTLE_SECONDS = 0.25

        /** Nach wie vielen Einheiten der Zwischenstand gesichert wird. */
        const val CACHE_FLUSH_INTERVAL = 10

        /** Vermerk an einer Einheit ohne Bestwerte-Kurve. */
        const val NO_CURVE_FLAG = "power_curve_unavailable"

        /** Version des Cache-Formats. */
        const val CACHE_SCHEMA_VERSION = 2L

        /** Tage des Quick-Exports, heute eingeschlossen. */
        const val QUICK_WINDOW_DAYS = 7

        /** Rückblick des 1-Klick-Laufs in Tagen. */
        const val BACKFILL_LOOKBACK_DAYS = 365

        /** Zwei Aufzeichnungen derselben Sportart in dieser Spanne gelten als möglicher Doppelgänger. */
        const val DUPLICATE_WINDOW_SEC = 300

        /** Standardzahl der Plan-Tage. */
        const val PLAN_DAYS_DEFAULT = 14

        /** Erlaubte Plan-Tage. */
        val PLAN_DAYS_OPTIONS: List<Int> = listOf(7, 14, 21, 28)

        /** Höchstzahl der Einheiten eines Spezialexports. */
        const val SPECIAL_EXPORT_MAX_ACTIVITIES = 150

        /** Vergleichszeitraum der Einordnung je Einheit in Tagen. */
        const val REFERENCE_DAYS = 90

        /** Vorlauf der Wellness-Abfrage vor der ältesten Einheit in Tagen. */
        const val WELLNESS_LEAD_DAYS = 42

        /** Felder, die eine Neuverarbeitung nicht liefern kann, wenn sie diesmal fehlen. */
        private val KEEP_IF_MISSING = listOf("context_factors", "recovery_context")

        /** Standard-Drosselung: Millisekunden warten. */
        val DEFAULT_SLEEP: (Long) -> Unit = { ms -> if (ms > 0) Thread.sleep(ms) }
    }

    // =====================================================================
    // Hilfen
    // =====================================================================

    private fun throttlePause(throttle: Double, sleep: (Long) -> Unit) {
        if (throttle != 0.0) sleep(Math.round(throttle * 1000.0))
    }

    private fun activityDay(act: Any?): String {
        val m: Obj = Dyn.obj(act) ?: emptyMap()
        return PyText.prefix(PyText.strOrEmpty(PyText.or(m["start_date_local"], m["date"])), 10)
    }

    private fun seriesAsList(series: Any?): List<Any?> = (series as? List<Any?>) ?: emptyList()

    /** `_sanitize_non_finite`: ersetzt NaN und Unendlich durch null. Liefert (Objekt, geändert). */
    @Suppress("UNCHECKED_CAST")
    private fun sanitizeNonFinite(obj: Any?): Pair<Any?, Boolean> {
        when (obj) {
            is Double -> return if (!obj.isFinite()) Pair(null, true) else Pair(obj, false)
            is MutableMap<*, *> -> {
                val map = obj as MutableMap<String, Any?>
                var changed = false
                for (key in ArrayList(map.keys)) {
                    val (new, did) = sanitizeNonFinite(map[key])
                    if (did) {
                        map[key] = new
                        changed = true
                    }
                }
                return Pair(obj, changed)
            }
            is MutableList<*> -> {
                val list = obj as MutableList<Any?>
                var changed = false
                for (idx in list.indices) {
                    val (new, did) = sanitizeNonFinite(list[idx])
                    if (did) {
                        list[idx] = new
                        changed = true
                    }
                }
                return Pair(obj, changed)
            }
            else -> return Pair(obj, false)
        }
    }

    // =====================================================================
    // Cache
    // =====================================================================

    /** Ob eine Einheit eine Bestwerte-Kurve braucht, die sich noch holen lässt. */
    fun needsPowerCurve(act: Any?): Boolean {
        val m = Dyn.obj(act) ?: return false
        if (m["sport"] == "running") return false
        if (Py.truthy(m[NO_CURVE_FLAG])) return false
        return !Py.truthy(Dyn.obj(m["deep_analysis"])?.get("power_curve"))
    }

    /**
     * Entfernt die sekündlichen Zeitreihen vor dem Ablegen im Cache. Liefert eine **Kopie**;
     * das Original bleibt unverändert.
     */
    fun stripTimeseries(activity: Obj): Obj {
        val deep = Dyn.obj(activity["deep_analysis"])
        if (deep == null || !(deep.containsKey("power_timeseries") || deep.containsKey("pace_timeseries"))) {
            return activity
        }
        val trimmed = LinkedHashMap<String, Any?>(deep)
        val powerSeries = trimmed.remove("power_timeseries")
        val series = if (Py.truthy(powerSeries)) powerSeries else trimmed.remove("pace_timeseries")
        trimmed.remove("pace_timeseries")
        // Das verdichtete Verlaufsprofil bleibt: Das Detailarchiv zeigt den Verlauf auch später ohne neuen Abruf.
        if (Py.truthy(series) && !Py.truthy(trimmed[analysis.seriesProfileKey])) {
            val profile = analysis.condenseSeries(seriesAsList(series), analysis.seriesProfilePoints)
            if (profile.isNotEmpty()) trimmed[analysis.seriesProfileKey] = profile
        }
        val out = LinkedHashMap(activity)
        out["deep_analysis"] = trimmed
        return out
    }

    /**
     * Passt einen älteren Cache einmalig an. Liefert true, wenn geändert.
     * Version 1 → 2: Vermerk „keine Kurve" entfernen, NaN/Unendlich zu „kein Wert".
     */
    fun migrateCache(cacheData: MutableObj): Boolean {
        @Suppress("UNCHECKED_CAST")
        val meta: MutableObj = (cacheData["meta"] as? MutableMap<String, Any?>) ?: LinkedHashMap()
        val schema = meta["schema"]
        val version: Long = when (schema) {
            is Long -> schema
            is Int -> schema.toLong()
            is Boolean -> if (schema) 1L else 0L
            else -> 1L
        }
        if (version >= CACHE_SCHEMA_VERSION) return false

        for (act in (cacheData["activities"] as? List<*>).orEmpty()) {
            if (act is MutableMap<*, *>) {
                @Suppress("UNCHECKED_CAST")
                (act as MutableMap<String, Any?>).remove(NO_CURVE_FLAG)
                sanitizeNonFinite(act)
            }
        }

        meta["schema"] = CACHE_SCHEMA_VERSION
        cacheData["meta"] = meta
        return true
    }

    /** Liegt die Einheit mit vollständiger Tiefenanalyse vor? */
    fun hasFullDepth(act: Any?): Boolean = analysis.hasFullDepth(act)

    // =====================================================================
    // Auswahl
    // =====================================================================

    /** Alle Einheiten der letzten [days] Kalendertage (heute eingeschlossen), neueste zuerst. */
    fun selectRecentWindow(activities: List<Any?>?, days: Int = QUICK_WINDOW_DAYS, today: LocalDate = LocalDate.now()): List<Obj> {
        val firstDay = today.minusDays((maxOf(1, days) - 1).toLong()).toString()
        val picked = activities.orEmpty().mapNotNull { Dyn.obj(it) }.filter { PyText.cmp(activityDay(it), firstDay) >= 0 }
        return picked.sortedWith { a, b -> PyText.cmp(sortKey(b), sortKey(a)) }
    }

    /** Sortierschlüssel: Startzeit, sonst Datum. */
    private fun sortKey(a: Obj): String = PyText.strOrEmpty(PyText.or(a["start_date_local"], a["date"]))

    /** Einheiten, die im Cache fehlen oder ohne volle Tiefenanalyse liegen. Neueste zuerst. */
    fun selectBackfillActivities(
        activities: List<Any?>?,
        cachedActivities: List<Any?>?,
        excludeIds: List<Any?>? = null,
        limit: Int? = null,
    ): List<Obj> {
        val cacheById = HashMap<String, Obj>()
        for (a in cachedActivities.orEmpty()) {
            val m = Dyn.obj(a) ?: continue
            if (m["id"] != null) cacheById[Py.str(m["id"])] = m
        }
        val skip = excludeIds.orEmpty().map { Py.str(it) }.toSet()
        val pending = ArrayList<Obj>()
        for (raw in activities.orEmpty()) {
            val act = Dyn.obj(raw) ?: continue
            if (act["id"] == null) continue
            val actId = Py.str(act["id"])
            if (actId in skip) continue
            val cached = cacheById[actId]
            if (cached == null || !hasFullDepth(cached)) pending.add(act)
        }
        val sorted = pending.sortedWith { a, b -> PyText.cmp(PyText.strOrEmpty(b["start_date_local"]), PyText.strOrEmpty(a["start_date_local"])) }
        return if (limit != null && limit != 0) PyText.head(sorted, limit) else sorted
    }

    /** Entfernt Cache-Einheiten ab [firstDay], die Intervals.icu nicht mehr kennt. Liefert (neue Liste, Anzahl). */
    fun removeDeletedInWindow(cachedActivities: List<Any?>?, apiActivities: List<Any?>?, firstDay: String): Pair<MutableList<Any?>, Long> {
        val known = apiActivities.orEmpty().mapNotNull { Dyn.obj(it) }.map { Py.str(it["id"]) }.toSet()
        val kept = ArrayList<Any?>()
        var removed = 0L
        for (act in cachedActivities.orEmpty()) {
            val m = Dyn.obj(act)
            if (m != null && PyText.cmp(activityDay(m), firstDay) >= 0 && Py.str(m["id"]) !in known) {
                removed++
                continue
            }
            kept.add(act)
        }
        return Pair(kept, removed)
    }

    /** Einheiten, die noch nicht im Cache liegen. Neueste zuerst, höchstens [limit] (0/null = alle). */
    fun selectNewActivities(activities: List<Any?>?, cachedActivities: List<Any?>?, limit: Int? = 5): List<Obj> {
        val known = cachedActivities.orEmpty()
            .mapNotNull { Dyn.obj(it) }
            .filter { it["id"] != null }
            .map { Py.str(it["id"]) }
            .toSet()
        val fresh = activities.orEmpty()
            .mapNotNull { Dyn.obj(it) }
            .filter { Py.str(it["id"]) !in known }
            .sortedWith { a, b -> PyText.cmp(PyText.strOrEmpty(b["start_date_local"]), PyText.strOrEmpty(a["start_date_local"])) }
        return if (limit != null && limit != 0) PyText.head(fresh, limit) else fresh
    }

    /** Wochenzahl des Detailarchivs: Einstellung → gültiger Wert, sonst Standard. */
    fun normalizeDetailWeeks(value: Any?): Int {
        val weeks = PyText.parseInt(Py.str(value)) ?: return analysis.detailWeeksDefault
        return if (analysis.detailWeeksOptions.any { it.toLong() == weeks }) weeks.toInt() else analysis.detailWeeksDefault
    }

    /** Einheiten der letzten Wochen aus dem Cache (heute eingeschlossen), in Cache-Reihenfolge. */
    fun selectDetailWindow(cachedActivities: List<Any?>?, weeks: Any?, today: LocalDate = LocalDate.now()): List<Obj> {
        val days = normalizeDetailWeeks(weeks) * 7
        val firstDay = today.minusDays((days - 1).toLong()).toString()
        return cachedActivities.orEmpty().mapNotNull { Dyn.obj(it) }.filter { PyText.cmp(activityDay(it), firstDay) >= 0 }
    }

    /** Einheiten zwischen zwei ISO-Tagen (beide eingeschlossen), neueste zuerst. */
    fun selectDateRange(activities: List<Any?>?, firstDay: String, lastDay: String): List<Obj> {
        return activities.orEmpty()
            .mapNotNull { Dyn.obj(it) }
            .filter { PyText.cmp(firstDay, activityDay(it)) <= 0 && PyText.cmp(activityDay(it), lastDay) <= 0 }
            .sortedWith { a, b -> PyText.cmp(sortKey(b), sortKey(a)) }
    }

    /** Startzeit einer Einheit in Sekunden (lokale Zeit), null wenn unlesbar. */
    private fun startSeconds(act: Obj): Double? {
        val raw = PyText.prefix(PyText.strOrEmpty(PyText.or(act["start_date_local"], act["date"])), 19)
        val ldt: LocalDateTime = PyText.parseIsoDateTime(raw) ?: return null
        return ldt.atZone(ZoneId.systemDefault()).toEpochSecond().toDouble()
    }

    /** Paare gleicher Sportart mit Startzeiten innerhalb von [windowSec] (nur Hinweis, nichts wird entfernt). */
    fun findPossibleDuplicates(activities: List<Any?>?, windowSec: Int = DUPLICATE_WINDOW_SEC): List<List<Obj>> {
        class Row(val start: Double, val sport: Any?, val act: Obj)

        val rows = ArrayList<Row>()
        for (raw in activities.orEmpty()) {
            val act = Dyn.obj(raw) ?: continue
            val start = startSeconds(act) ?: continue
            val sport: Any? = if (Py.truthy(act["type"])) analysis.sportOf(act["type"]) else act["sport"]
            rows.add(Row(start, sport, act))
        }
        rows.sortBy { it.start }
        val pairs = ArrayList<List<Obj>>()
        for (i in rows.indices) {
            val r = rows[i]
            for (j in i + 1 until rows.size) {
                val r2 = rows[j]
                if (r2.start - r.start > windowSec) break
                if (r2.sport == r.sport && Py.str(r2.act["id"]) != Py.str(r.act["id"])) {
                    pairs.add(listOf(r.act, r2.act))
                }
            }
        }
        return pairs
    }

    // =====================================================================
    // Ergänzen und Zusammenführen
    // =====================================================================

    /**
     * Ergänzt fehlende Bestwerte-Kurven in gecachten Einheiten. Gibt die Zahl der ergänzten Kurven zurück.
     * Liefert die API keine Kurve, wird das vermerkt. Ein Fehler setzt keinen Vermerk.
     */
    fun backfillPowerCurves(
        fetchCurve: (Any?) -> Obj?,
        cacheData: MutableObj,
        shouldCancel: (() -> Boolean)? = null,
        statusCb: ((String) -> Unit)? = null,
        saveCb: ((MutableObj) -> Boolean?)? = null,
        limit: Int = 400,
        throttle: Double = THROTTLE_SECONDS,
        sleep: (Long) -> Unit = DEFAULT_SLEEP,
        debugLog: (String) -> Unit = {},
    ): Int {
        val activities = (cacheData["activities"] as? List<*>).orEmpty()
        val pending = PyText.head(activities.filter { needsPowerCurve(it) }, limit)
        if (pending.isEmpty()) return 0

        var filled = 0
        var changed = 0
        for ((idx, raw) in pending.withIndex()) {
            if (shouldCancel?.invoke() == true) break
            if (statusCb != null && idx % 5 == 0) {
                statusCb("Ergänze Bestwerte-Kurven (${idx + 1}/${pending.size})...")
            }
            @Suppress("UNCHECKED_CAST")
            val act = raw as MutableMap<String, Any?>
            val curve: Obj? = try {
                fetchCurve(act["id"])
            } catch (ex: Exception) {
                debugLog("[backfill] Kurve für ${Py.str(act["id"])} übersprungen: ${ex.message ?: ""}")
                continue
            }
            if (Py.truthy(curve)) {
                val deep = LinkedHashMap<String, Any?>(Dyn.obj(act["deep_analysis"]) ?: emptyMap())
                deep["power_curve"] = curve
                act["deep_analysis"] = deep
                filled++
            } else {
                act[NO_CURVE_FLAG] = true
            }
            changed++
            if (saveCb != null && idx % CACHE_FLUSH_INTERVAL == CACHE_FLUSH_INTERVAL - 1) saveCb(cacheData)
            throttlePause(throttle, sleep)
        }
        if (saveCb != null && changed > 0) saveCb(cacheData)
        return filled
    }

    /** Gespeicherte Plan-Tage → gültiger Wert, sonst Standard. */
    fun normalizePlanDays(value: Any?): Int {
        val days = PyText.parseInt(Py.str(value)) ?: return PLAN_DAYS_DEFAULT
        return if (PLAN_DAYS_OPTIONS.any { it.toLong() == days }) days.toInt() else PLAN_DAYS_DEFAULT
    }

    /** (ältester, jüngster) Tag des Plan-Zeitraums als ISO-Datum, heute eingeschlossen. */
    fun planWindow(days: Any?, today: LocalDate = LocalDate.now()): Pair<String, String> {
        val end = today.plusDays((normalizePlanDays(days) - 1).toLong())
        return Pair(today.toString(), end.toString())
    }

    /**
     * Holt die geplanten Workouts und baut das Plan-Dossier. Gibt (Markdown, Anzahl Workouts) zurück.
     * [generatedAt] ist der Zeitstempel im Kopf; Standard ist „jetzt".
     */
    fun exportTrainingPlan(
        api: IcuApiPort,
        athleteId: String,
        profile: Obj?,
        days: Any?,
        today: LocalDate = LocalDate.now(),
        logCb: ((String) -> Unit)? = null,
        generatedAt: LocalDateTime = LocalDateTime.now(),
    ): Pair<String, Int> {
        val (oldest, newest) = planWindow(days, today)
        val events = api.fetchPlannedEvents(athleteId, oldest, newest, logCb)
        val workouts = TrainingPlan.selectPlannedWorkouts(events, oldest, newest)
            .map { TrainingPlan.extractPlannedWorkout(it, profile) }
        val markdown = TrainingPlan.buildPlanMarkdown(workouts, profile, oldest, newest, generatedAt)
        return Pair(markdown, workouts.size)
    }

    /**
     * Fügt Einheiten in den Cache ein oder aktualisiert sie an bestehender Position.
     * Liefert eine neue Liste, nach Startdatum absteigend sortiert.
     */
    fun upsertCacheActivities(cacheActivities: List<Any?>?, newActivities: List<Any?>?): MutableList<Any?> {
        val idMap = HashMap<String, Int>()
        val result = ArrayList<Any?>()

        for (act in cacheActivities.orEmpty()) {
            val m = Dyn.obj(act) ?: continue
            val actId = if (m["id"] != null) Py.str(m["id"]) else null
            if (!actId.isNullOrEmpty()) idMap[actId] = result.size
            result.add(LinkedHashMap(m))
        }

        for (act in newActivities.orEmpty()) {
            val m = Dyn.obj(act) ?: continue
            val trimmed = stripTimeseries(m)
            val actId = if (trimmed["id"] != null) Py.str(trimmed["id"]) else null
            val existing = if (!actId.isNullOrEmpty()) idMap[actId] else null
            if (existing != null) {
                result[existing] = mergeWithCached(Dyn.obj(result[existing]) ?: emptyMap(), trimmed)
            } else {
                if (!actId.isNullOrEmpty()) idMap[actId] = result.size
                result.add(trimmed)
            }
        }

        val sorted = result.map { Dyn.obj(it) ?: emptyMap() }
            .sortedWith { a, b -> PyText.cmp(sortKey(b), sortKey(a)) }
        return ArrayList<Any?>(sorted)
    }

    /** Neue Fassung einer Einheit, ohne Vorhandenes zu verlieren. */
    private fun mergeWithCached(old: Obj, new: Obj): Obj {
        val merged = LinkedHashMap(new)
        for (key in KEEP_IF_MISSING) {
            if (!Py.truthy(merged[key]) && Py.truthy(old[key])) merged[key] = old[key]
        }
        if (hasFullDepth(merged)) return merged

        val oldDeep: Obj = Dyn.obj(old["deep_analysis"]) ?: emptyMap()
        val newDeep: Obj = Dyn.obj(merged["deep_analysis"]) ?: emptyMap()
        if (oldDeep.isNotEmpty()) {
            val combined = LinkedHashMap<String, Any?>(oldDeep)
            combined.putAll(newDeep)
            merged["deep_analysis"] = combined
        }
        if (hasFullDepth(old)) {
            merged.remove(analysis.deepMissingFlag)
            merged[analysis.deepDoneFlag] = true
        }
        return merged
    }

    // =====================================================================
    // Tiefe und Ablauf
    // =====================================================================

    /**
     * Verarbeitet Einheiten mit voller Tiefenanalyse und legt sie im Cache ab. Fehlerisoliert,
     * abbrechbar, mit Zwischensicherung. Mit [keepFull] werden die vollständigen Objekte zusätzlich zurückgegeben.
     */
    fun processFullDepth(
        api: IcuApiPort,
        activities: List<Any?>?,
        wellnessMap: Obj,
        profile: Obj?,
        cacheData: MutableObj,
        shouldCancel: (() -> Boolean)? = null,
        statusCb: ((Double, String) -> Unit)? = null,
        saveCb: ((MutableObj) -> Boolean?)? = null,
        progress: Pair<Double, Double> = 0.0 to 1.0,
        label: String = "Analysiere",
        keepFull: Boolean = false,
        throttle: Double = THROTTLE_SECONDS,
        sleep: (Long) -> Unit = DEFAULT_SLEEP,
        debugLog: (String) -> Unit = {},
    ): FullDepthResult {
        val full = ArrayList<Any?>()
        var done = 0L
        var skipped = 0L
        var incomplete = 0L
        var cancelled = false
        var saveFailed = false
        val list = activities.orEmpty()
        val total = list.size
        val (lo, hi) = progress
        val cachedById = HashMap<String, Obj>()
        for (a in (cacheData["activities"] as? List<*>).orEmpty()) {
            val m = Dyn.obj(a) ?: continue
            cachedById[Py.str(m["id"])] = m
        }
        var pendingFlush = 0

        for ((idx, raw) in list.withIndex()) {
            if (shouldCancel?.invoke() == true) {
                cancelled = true
                break
            }
            val act: Obj = Dyn.obj(raw) ?: throw IllegalArgumentException("Einheit ist kein Objekt")
            statusCb?.invoke(
                lo + (hi - lo) * (idx.toDouble() / maxOf(total, 1)),
                "[${idx + 1}/$total] $label: ${Py.str(PyText.or(act["name"], act["id"]))}...",
            )

            var processed: Obj? = try {
                api.processSingleActivity(act, wellnessMap, true, profile)
            } catch (ex: Exception) {
                skipped++
                debugLog("[process_full_depth] Einheit ${Py.str(act["id"])} übersprungen: ${ex.message ?: ""}")
                null
            }

            if (processed != null) {
                processed = carryOverContext(processed, cachedById)
                if (Py.truthy(processed[analysis.deepMissingFlag])) incomplete++
                if (keepFull) full.add(processed)
                cacheData["activities"] = upsertCacheActivities(cacheData["activities"] as? List<Any?>, listOf(processed))
                done++
                pendingFlush++
            }

            if (saveCb != null && pendingFlush >= CACHE_FLUSH_INTERVAL) {
                if (saveCb(cacheData) == false) saveFailed = true
                pendingFlush = 0
            }
            throttlePause(throttle, sleep)
        }

        if (saveCb != null && pendingFlush > 0) {
            if (saveCb(cacheData) == false) saveFailed = true
        }
        return FullDepthResult(full, done, skipped, incomplete, cancelled, saveFailed)
    }

    /** Übernimmt eigene Kontextangaben aus dem Cache in eine frisch verarbeitete Einheit. */
    private fun carryOverContext(processed: Obj, cachedById: Map<String, Obj>): Obj {
        val old = cachedById[Py.str(processed["id"])]
        if (old != null && old.isNotEmpty() && !Py.truthy(processed["context_factors"]) && Py.truthy(old["context_factors"])) {
            val copy = LinkedHashMap(processed)
            copy["context_factors"] = old["context_factors"]
            return copy
        }
        return processed
    }

    /**
     * Der 1-Klick-Lauf „Nach dem Training". Schritte: Aktivitätenliste und Wellness, frische
     * Verarbeitung der letzten 7 Tage, Nachlauf älterer Einheiten, Bestwerte-Kurven, Berichte.
     * Ergebnis: Objekt mit den Schlüsseln `quick_md`, `quick_count`, `history_md`, `details_md`,
     * `window_ids`, `skipped`, `incomplete`, `removed`, `backfilled`, `backfill_pending`,
     * `cancelled`, `save_failed`, `duplicates`, `wellness_error`, `detail_count`,
     * `quick_activities`, `wellness_map`.
     */
    fun runOneClick(
        api: IcuApiPort,
        athleteId: String,
        profile: Obj?,
        cacheData: MutableObj,
        includeWellness: Boolean = true,
        detailWeeks: Any? = analysis.detailWeeksDefault,
        shouldCancel: (() -> Boolean)? = null,
        statusCb: ((Double, String) -> Unit)? = null,
        saveCb: ((MutableObj) -> Boolean?)? = null,
        today: LocalDate = LocalDate.now(),
        throttle: Double = THROTTLE_SECONDS,
        sleep: (Long) -> Unit = DEFAULT_SLEEP,
        debugLog: (String) -> Unit = {},
    ): MutableObj {
        val status: (Double, String) -> Unit = statusCb ?: { _, _ -> }
        var quickMd: String? = null
        var quickCount = 0L
        var historyMd: String? = null
        var detailsMd: String? = null
        var skipped = 0L
        var incomplete = 0L
        var removed = 0L
        var backfilled = 0L
        var backfillPending = 0L
        var cancelled = false
        var saveFailed = false
        var wellnessError: String? = null
        var detailCount = 0L
        var quickActivities: List<Any?> = emptyList()

        status(0.08, "Lade Aktivitätenliste (12 Monate)...")
        val activities = api.fetchActivitiesSince(athleteId, BACKFILL_LOOKBACK_DAYS)

        var wellnessMap: Obj = LinkedHashMap()
        if (includeWellness) {
            status(0.12, "Lade Erholungsdaten...")
            val oldest = today.minusDays((BACKFILL_LOOKBACK_DAYS + WELLNESS_LEAD_DAYS).toLong()).toString()
            wellnessMap = api.fetchWellnessMap(athleteId, oldest, today.toString())
            wellnessError = api.wellnessError
        }

        val window = selectRecentWindow(activities, QUICK_WINDOW_DAYS, today)
        val windowIds: List<Any?> = window.map { Py.str(it["id"]) }
        val duplicates = findPossibleDuplicates(window)
        val firstDay = today.minusDays((QUICK_WINDOW_DAYS - 1).toLong()).toString()
        val (kept, removedNow) = removeDeletedInWindow(cacheData["activities"] as? List<Any?>, activities, firstDay)
        cacheData["activities"] = kept
        removed = removedNow

        // Die letzten 7 Tage, frisch und vollständig.
        val quick = processFullDepth(
            api, window, wellnessMap, profile, cacheData,
            shouldCancel = shouldCancel, statusCb = statusCb, saveCb = saveCb,
            progress = 0.15 to 0.4, label = "Analysiere", keepFull = true,
            throttle = throttle, sleep = sleep, debugLog = debugLog,
        )
        skipped += quick.skipped
        incomplete += quick.incomplete
        saveFailed = saveFailed || quick.saveFailed
        cancelled = quick.cancelled

        // Nachlauf älterer Einheiten.
        if (!cancelled) {
            val pending = selectBackfillActivities(activities, cacheData["activities"] as? List<Any?>, windowIds)
            if (pending.isNotEmpty()) {
                val back = processFullDepth(
                    api, pending, wellnessMap, profile, cacheData,
                    shouldCancel = shouldCancel, statusCb = statusCb, saveCb = saveCb,
                    progress = 0.4 to 0.8, label = "Nachlauf",
                    throttle = throttle, sleep = sleep, debugLog = debugLog,
                )
                backfilled = back.done
                skipped += back.skipped
                incomplete += back.incomplete
                saveFailed = saveFailed || back.saveFailed
                cancelled = back.cancelled
            }
            backfillPending = selectBackfillActivities(activities, cacheData["activities"] as? List<Any?>, windowIds).size.toLong()
        }

        // Bestwerte-Kurven für Einheiten ohne Stream-Kurve.
        if (!cancelled) {
            backfillPowerCurves(
                fetchCurve = { actId -> api.fetchPowerCurveOnly(actId) },
                cacheData = cacheData,
                shouldCancel = shouldCancel,
                statusCb = { text -> status(0.82, text) },
                saveCb = saveCb,
                throttle = throttle,
                sleep = sleep,
                debugLog = debugLog,
            )
        }

        // Berichte.
        val history: List<Any?> = (cacheData["activities"] as? List<Any?>).orEmpty()
        val completeWindow = !quick.cancelled
        if (quick.full.isNotEmpty() && completeWindow) {
            status(0.85, "Erstelle Quick-Export...")
            quickMd = analysis.buildQuickMarkdown(quick.full, profile, wellnessMap, history, REFERENCE_DAYS)
            quickCount = quick.full.size.toLong()
            quickActivities = quick.full
        }

        status(0.88, "Erstelle Historie und Detailarchiv...")
        historyMd = analysis.buildHistoryMarkdown(history, profile, wellnessMap)
        val detailActs = selectDetailWindow(history, detailWeeks, today)
        detailCount = detailActs.size.toLong()
        detailsMd = analysis.buildDetailMarkdown(
            detailActs, profile, wellnessMap, history, REFERENCE_DAYS,
            "Detailarchiv",
            "Letzte ${normalizeDetailWeeks(detailWeeks)} Wochen aus dem lokalen Verlauf.",
        )

        if (saveCb != null && saveCb(cacheData) == false) saveFailed = true

        val result = LinkedHashMap<String, Any?>()
        result["quick_md"] = quickMd
        result["quick_count"] = quickCount
        result["history_md"] = historyMd
        result["details_md"] = detailsMd
        result["window_ids"] = windowIds
        result["skipped"] = skipped
        result["incomplete"] = incomplete
        result["removed"] = removed
        result["backfilled"] = backfilled
        result["backfill_pending"] = backfillPending
        result["cancelled"] = cancelled
        result["save_failed"] = saveFailed
        result["duplicates"] = duplicates
        result["wellness_error"] = wellnessError
        result["detail_count"] = detailCount
        result["quick_activities"] = quickActivities
        result["wellness_map"] = wellnessMap
        return result
    }
}
