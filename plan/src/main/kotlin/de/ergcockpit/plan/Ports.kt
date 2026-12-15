package de.ergcockpit.plan

import de.ergcockpit.dyn.Obj

/**
 * Analysefunktionen aus `intervals_analysis.py`, die `ExportSupport` aufruft (Python: `analysis.…`).
 * Wird von außen implementiert (Modul `report`). Die Signaturen entsprechen der Python-Fassung,
 * `session` entfällt. Standardwerte der Python-Funktionen, die der Export nie überschreibt,
 * liegen bei der Implementierung.
 */
interface AnalysisPort {
    /** `DEEP_DONE_FLAG`: Vermerk „Tiefenanalyse vollständig". */
    val deepDoneFlag: String

    /** `DEEP_MISSING_FLAG`: Vermerk „Tiefenanalyse unvollständig". */
    val deepMissingFlag: String

    /** `SERIES_PROFILE_KEY`: Schlüssel des verdichteten Verlaufsprofils. */
    val seriesProfileKey: String

    /** `SERIES_PROFILE_POINTS`: Stützpunktzahl des Verlaufsprofils. */
    val seriesProfilePoints: Int

    /** `DETAIL_WEEKS_OPTIONS`: erlaubte Wochenzahlen des Detailarchivs. */
    val detailWeeksOptions: List<Int>

    /** `DETAIL_WEEKS_DEFAULT`: Standard-Wochenzahl des Detailarchivs. */
    val detailWeeksDefault: Int

    /** `sport_of(activity_type)`: "running" oder "cycling". */
    fun sportOf(activityType: Any?): String

    /** `has_full_depth(act)`: liegt die Einheit mit vollständiger Tiefenanalyse vor? */
    fun hasFullDepth(act: Any?): Boolean

    /** `condense_series(series, max_points)`: verdichtet eine Zeitreihe auf wenige Stützpunkte. */
    fun condenseSeries(series: List<Any?>, maxPoints: Int): List<Any?>

    /** `build_quick_markdown(activities_list, profile, wellness_map, history_activities=…, reference_days=…)`. */
    fun buildQuickMarkdown(
        activities: List<Any?>,
        profile: Obj?,
        wellnessMap: Obj?,
        historyActivities: List<Any?>?,
        referenceDays: Int,
    ): String

    /** `build_history_markdown(activities_list, profile, wellness_map)`. */
    fun buildHistoryMarkdown(activities: List<Any?>, profile: Obj?, wellnessMap: Obj?): String

    /** `build_detail_markdown(activities_list, profile, wellness_map, history_activities=…, reference_days=…, title=…, scope_note=…)`. */
    fun buildDetailMarkdown(
        activities: List<Any?>,
        profile: Obj?,
        wellnessMap: Obj?,
        historyActivities: List<Any?>?,
        referenceDays: Int,
        title: String,
        scopeNote: String,
    ): String
}

/**
 * Die Intervals.icu-Aufrufe, die `ExportSupport` über das `api`-Objekt braucht (Python: `api.…`).
 * Der Session-Parameter entfällt. Fehler werden als Exception geworfen (wie in Python).
 */
interface IcuApiPort {
    /** `wellness_error`: Meldung des letzten Wellness-Abrufs, null wenn ok. */
    val wellnessError: String?

    /**
     * `fetch_activities_since(session, athlete_id, days_back)`: alle relevanten Einheiten der
     * letzten [daysBack] Tage. Muss die Einheiten als Objekte (Map) liefern.
     */
    fun fetchActivitiesSince(athleteId: String, daysBack: Int): List<Any?>

    /**
     * `fetch_wellness_map(session, athlete_id, oldest, newest)`: Tag (ISO) → verdichtete Wellness-Werte.
     */
    fun fetchWellnessMap(athleteId: String, oldestDate: String, newestDate: String): Obj

    /**
     * `fetch_planned_events(session, athlete_id, oldest, newest, log_cb=…)`: Kalendereinträge
     * des Zeitraums (mit aufgelösten Prozentzielen).
     */
    fun fetchPlannedEvents(
        athleteId: String,
        oldestDate: String,
        newestDate: String,
        logCb: ((String) -> Unit)? = null,
    ): List<Any?>

    /**
     * `process_single_activity(session, act, wellness_map, do_deep=True, profile=…)`:
     * vollständige Verarbeitung einer Einheit inkl. Intervalle und Tiefenanalyse.
     * `doDeep` ist im Export immer true (Python übergibt dort `True`).
     */
    fun processSingleActivity(act: Obj, wellnessMap: Obj, doDeep: Boolean, profile: Obj?): Obj

    /** `fetch_power_curve_only(session, act_id)`: Bestwerte-Kurve; leer, wenn die Einheit keine hat. */
    fun fetchPowerCurveOnly(actId: Any?): Obj
}
