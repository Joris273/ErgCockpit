package de.ergcockpit.report

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Öffentliche Fassade der Auswertung (Port von intervals_analysis.py).
 *
 * Jede Funktion trägt den camelCase-Namen ihres Python-Vorbilds. Die Implementierung liegt in den
 * Dateien dieses Pakets; die Fassade bündelt sie, damit Aufrufer und Tests eine einzige Stelle haben.
 * Python-Helfer mit führendem Unterstrich sind als `internal` Funktionen in den Dateien umgesetzt.
 */
object Analysis {

    // ---------- Grundlagen und Streams ----------

    fun hasFullDepth(act: Any?): Boolean = de.ergcockpit.report.hasFullDepth(act)

    fun sportOf(activityType: Any?): String = de.ergcockpit.report.sportOf(activityType)

    fun speedToPace(speedMs: Any?): Long? = de.ergcockpit.report.speedToPace(speedMs)

    /** Python `safe_cast(val, int)`; hier als eigene Funktion, weil Kotlin keinen Typ-Parameter als Wert übergibt. */
    fun safeCastInt(value: Any?): Long? = RPy.safeInt(value)

    /** Python `safe_cast(val, float)`, siehe [safeCastInt]. */
    fun safeCastFloat(value: Any?): Double? = RPy.safeFloat(value)

    /** Python `fmt_duration` (nur Minuten/Sekunden, ohne Stundenanzeige). */
    fun fmtDuration(secs: Int): String = de.ergcockpit.report.fmtDuration(secs)

    fun formatDuration(secs: Any?): String = RPy.formatDuration(secs)

    fun formatTimeOffset(secs: Any?): String = RPy.formatTimeOffset(secs)

    fun isUnstructuredOutdoor(act: Map<String, Any?>, rawIntervals: List<Any?>?): Boolean =
        de.ergcockpit.report.isUnstructuredOutdoor(act, rawIntervals)

    fun computePowerCurve(watts: List<Any?>): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.computePowerCurve(watts)

    fun computeCoastingStats(watts: List<Any?>): LinkedHashMap<String, Any?>? =
        de.ergcockpit.report.computeCoastingStats(watts)

    fun calculateNormalizedPower(wattsList: List<Any?>): Long = de.ergcockpit.report.calculateNormalizedPower(wattsList)

    fun computePacingSegments(
        watts: List<Any?>?,
        hr: List<Any?>? = null,
        cadence: List<Any?>? = null,
        nSegments: Int = 4,
    ): List<LinkedHashMap<String, Any?>> = de.ergcockpit.report.computePacingSegments(watts, hr, cadence, nSegments)

    fun detectEfforts(
        watts: List<Any?>,
        hr: List<Any?>?,
        ftp: Double?,
        cadence: List<Any?>? = null,
    ): List<LinkedHashMap<String, Any?>> = de.ergcockpit.report.detectEfforts(watts, hr, ftp, cadence)

    fun downsampleSeries(watts: List<Any?>, hr: List<Any?>?): List<LinkedHashMap<String, Any?>> =
        de.ergcockpit.report.downsampleSeries(watts, hr)

    fun powerHistogram(watts: List<Any?>): LinkedHashMap<String, Any?> = de.ergcockpit.report.powerHistogram(watts)

    fun detectPaceEfforts(speed: List<Any?>, hr: List<Any?>?, thresholdSpeed: Double?): List<LinkedHashMap<String, Any?>> =
        de.ergcockpit.report.detectPaceEfforts(speed, hr, thresholdSpeed)

    fun computePaceCurve(speed: List<Any?>): LinkedHashMap<String, Any?> = de.ergcockpit.report.computePaceCurve(speed)

    fun downsamplePaceSeries(speed: List<Any?>, hr: List<Any?>?): List<LinkedHashMap<String, Any?>> =
        de.ergcockpit.report.downsamplePaceSeries(speed, hr)

    fun paceHistogram(speed: List<Any?>): LinkedHashMap<String, Any?> = de.ergcockpit.report.paceHistogram(speed)

    // ---------- Extraktion, Zonen, Profil ----------

    fun extractWellness(rec: Map<String, Any?>): LinkedHashMap<String, Any?> = de.ergcockpit.report.extractWellness(rec)

    fun wellnessScaleText(field: String, value: Any?): String = de.ergcockpit.report.wellnessScaleText(field, value)

    fun fmtNumber(value: Any?, spec: String = ".1f", suffix: String = "", empty: String = "-"): String =
        de.ergcockpit.report.fmtNumber(value, spec, suffix, empty)

    fun parseZoneTimes(rawZones: Any?): LinkedHashMap<String, Any?> = de.ergcockpit.report.parseZoneTimes(rawZones)

    fun exclusiveZoneTimes(zones: Map<String, Any?>?): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.exclusiveZoneTimes(zones)

    fun overlappingZoneTimes(zones: Map<String, Any?>?): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.overlappingZoneTimes(zones)

    fun parseZoneDefinitions(
        rawZones: Any?,
        names: Any? = null,
        reference: Double? = null,
    ): LinkedHashMap<String, ZoneBound> = de.ergcockpit.report.parseZoneDefinitions(rawZones, names, reference)

    fun zoneBoundsFromActivity(activityData: Map<String, Any?>, sport: String = "cycling"): LinkedHashMap<String, LinkedHashMap<String, ZoneBound>> =
        de.ergcockpit.report.zoneBoundsFromActivity(activityData, sport)

    fun formatZoneRange(bounds: Map<String, ZoneBound>?, zoneId: String, unit: String = "W"): String =
        de.ergcockpit.report.formatZoneRange(bounds, zoneId, unit)

    fun applyZoneNames(bounds: Map<String, ZoneBound>?, names: Any?): LinkedHashMap<String, ZoneBound> =
        de.ergcockpit.report.applyZoneNames(bounds, names)

    fun zoneLabel(bounds: Map<String, ZoneBound>?, zoneId: String): String = de.ergcockpit.report.zoneLabel(bounds, zoneId)

    fun activityFtp(act: Map<String, Any?>?, profile: Map<String, Any?>? = null): Long? =
        de.ergcockpit.report.activityFtp(act, profile)

    fun activityWeight(act: Map<String, Any?>?, profile: Map<String, Any?>? = null, wellnessMap: Map<String, Any?>? = null): Any? =
        de.ergcockpit.report.activityWeight(act, profile, wellnessMap)

    fun summarizeBodyMetrics(wellnessMap: Map<String, Any?>?, today: LocalDate = LocalDate.now()): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.summarizeBodyMetrics(wellnessMap, today)

    fun extractMetrics(
        basic: Map<String, Any?>,
        details: Map<String, Any?>,
        rawIntervals: List<Any?>?,
        wellnessForDate: Map<String, Any?>? = null,
        deepAnalysis: Map<String, Any?>? = null,
        contextFactors: Map<String, Any?>? = null,
        hrvSummary: Map<String, Any?>? = null,
    ): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.extractMetrics(basic, details, rawIntervals, wellnessForDate, deepAnalysis, contextFactors, hrvSummary)

    fun wantsHrvStreams(activity: Map<String, Any?>?): Boolean = de.ergcockpit.report.wantsHrvStreams(activity)

    fun summarizeHrvStreams(streams: Any?): LinkedHashMap<String, Any?> = de.ergcockpit.report.summarizeHrvStreams(streams)

    fun pruneEmptyAndNulls(obj: Any?): Any? = de.ergcockpit.report.pruneEmptyAndNulls(obj)

    fun filterWorkIntervals(intervals: List<Map<String, Any?>>?, maxLaps: Int = 15): List<Map<String, Any?>> =
        de.ergcockpit.report.filterWorkIntervals(intervals, maxLaps)

    fun optimizeActivityForHistory(activity: Map<String, Any?>, isRecent: Boolean = false): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.optimizeActivityForHistory(activity, isRecent)

    fun buildFinalJson(
        activitiesList: List<Map<String, Any?>>,
        profile: Map<String, Any?>?,
        wellnessMap: Map<String, Any?>? = null,
        mode: String = "quick",
        recentDays: Int = 30,
        now: LocalDateTime = LocalDateTime.now(),
    ): LinkedHashMap<String, Any?> = de.ergcockpit.report.buildFinalJson(activitiesList, profile, wellnessMap, mode, recentDays, now)

    // ---------- Trends ----------

    fun powerCurveFromResponse(pc: Any?): LinkedHashMap<String, Any?> = de.ergcockpit.report.powerCurveFromResponse(pc)

    fun monthOf(activity: Map<String, Any?>): String = de.ergcockpit.report.monthOf(activity)

    fun groupByMonth(activities: List<Map<String, Any?>>?): LinkedHashMap<String, MutableList<Map<String, Any?>>> =
        de.ergcockpit.report.groupByMonth(activities)

    fun plausibleDecoupling(values: List<Any?>): List<Any?> = de.ergcockpit.report.plausibleDecoupling(values)

    fun isEnduranceSession(activity: Map<String, Any?>): Boolean = de.ergcockpit.report.isEnduranceSession(activity)

    fun buildMmpProgression(
        activities: List<Map<String, Any?>>?,
        weightKg: Any? = null,
        wellnessMap: Map<String, Any?>? = null,
    ): LinkedHashMap<String, Any?> = de.ergcockpit.report.buildMmpProgression(activities, weightKg, wellnessMap)

    fun buildEfficiencyTrend(activities: List<Map<String, Any?>>?): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.buildEfficiencyTrend(activities)

    fun buildLoadBalance(activities: List<Map<String, Any?>>?, wellnessMap: Map<String, Any?>? = null): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.buildLoadBalance(activities, wellnessMap)

    fun buildZoneDistribution(activities: List<Map<String, Any?>>?): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.buildZoneDistribution(activities)

    fun threeZoneSplit(powerZonesSec: Map<String, Any?>?): List<Double>? = de.ergcockpit.report.threeZoneSplit(powerZonesSec)

    fun polarizationIndex(lowPct: Double, midPct: Double, highPct: Double): Double =
        de.ergcockpit.report.polarizationIndex(lowPct, midPct, highPct)

    fun selectKeySessions(activities: List<Map<String, Any?>>?, limit: Int = 8): List<LinkedHashMap<String, Any?>> =
        de.ergcockpit.report.selectKeySessions(activities, limit)

    fun buildWeightProgression(activities: List<Map<String, Any?>>?, wellnessMap: Map<String, Any?>? = null): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.buildWeightProgression(activities, wellnessMap)

    // ---------- Wellness ----------

    fun aggregateWellnessMonthly(wellnessMap: Map<String, Any?>?): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.aggregateWellnessMonthly(wellnessMap)

    fun detectWellnessAnomalies(wellnessMap: Map<String, Any?>?, limit: Int = 25): List<LinkedHashMap<String, Any?>> =
        de.ergcockpit.report.detectWellnessAnomalies(wellnessMap, limit)

    fun countWellnessAnomalies(wellnessMap: Map<String, Any?>?): Int = de.ergcockpit.report.countWellnessAnomalies(wellnessMap)

    fun hrvTrendPhases(wellnessMap: Map<String, Any?>?): List<LinkedHashMap<String, Any?>> =
        de.ergcockpit.report.hrvTrendPhases(wellnessMap)

    fun wellnessBaseline(
        wellnessMap: Map<String, Any?>?,
        beforeDate: String?,
        field: String = "hrv",
        windowDays: Int = WELLNESS_BASELINE_WINDOW_DAYS,
    ): LinkedHashMap<String, Any?> = de.ergcockpit.report.wellnessBaseline(wellnessMap, beforeDate, field, windowDays)

    fun condenseSeries(series: List<Map<String, Any?>>?, maxPoints: Int = 60): List<LinkedHashMap<String, Any?>> =
        de.ergcockpit.report.condenseSeries(series, maxPoints)

    fun buildReferenceContext(activity: Map<String, Any?>?, historyActivities: List<Map<String, Any?>>?, days: Int = 90): LinkedHashMap<String, Any?> =
        de.ergcockpit.report.buildReferenceContext(activity, historyActivities, days)

    fun classifyEffort(
        effort: Map<String, Any?>,
        ftp: Double? = null,
        thresholdSpeed: Double? = null,
        zones: Map<String, Any?>? = null,
    ): String = de.ergcockpit.report.classifyEffort(effort, ftp, thresholdSpeed, zones)

    fun formBefore(activity: Map<String, Any?>, wellnessMap: Map<String, Any?>?): Map<String, Any?> =
        de.ergcockpit.report.formBefore(activity, wellnessMap)

    fun sweetSpotRangeText(sportProfile: Map<String, Any?>?, ftp: Any?): String = de.ergcockpit.report.sweetSpotRangeText(sportProfile, ftp)

    // ---------- Markdown ----------

    fun buildHistoryMarkdown(
        activitiesList: List<Map<String, Any?>>?,
        profile: Map<String, Any?>?,
        wellnessMap: Map<String, Any?>? = null,
        recentDays: Int = 60,
    ): String = de.ergcockpit.report.buildHistoryMarkdown(activitiesList, profile, wellnessMap, recentDays)

    fun buildQuickMarkdown(
        activitiesList: List<Map<String, Any?>>,
        profile: Map<String, Any?>?,
        wellnessMap: Map<String, Any?>? = null,
        historyActivities: List<Map<String, Any?>>? = null,
        referenceDays: Int = 90,
        now: LocalDateTime = LocalDateTime.now(),
    ): String = de.ergcockpit.report.buildQuickMarkdown(activitiesList, profile, wellnessMap, historyActivities, referenceDays, now)

    fun buildDetailMarkdown(
        activitiesList: List<Map<String, Any?>>?,
        profile: Map<String, Any?>?,
        wellnessMap: Map<String, Any?>? = null,
        historyActivities: List<Map<String, Any?>>? = null,
        referenceDays: Int = 90,
        title: String = "Detailarchiv",
        scopeNote: String = "",
        now: LocalDateTime = LocalDateTime.now(),
    ): String = de.ergcockpit.report.buildDetailMarkdown(
        activitiesList, profile, wellnessMap, historyActivities, referenceDays, title, scopeNote, now,
    )
}
