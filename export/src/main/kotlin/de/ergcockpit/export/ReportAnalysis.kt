package de.ergcockpit.export

import de.ergcockpit.dyn.Obj
import de.ergcockpit.plan.AnalysisPort
import de.ergcockpit.report.Analysis
import de.ergcockpit.report.DEEP_DONE_FLAG
import de.ergcockpit.report.DEEP_MISSING_FLAG
import de.ergcockpit.report.DETAIL_WEEKS_DEFAULT
import de.ergcockpit.report.DETAIL_WEEKS_OPTIONS
import de.ergcockpit.report.SERIES_PROFILE_KEY
import de.ergcockpit.report.SERIES_PROFILE_POINTS
import java.time.LocalDateTime

/**
 * Dünner Adapter von [AnalysisPort] (Modul `plan`) auf die Fassade des Moduls `report`.
 *
 * [now] liefert den Zeitstempel, den die Berichte im Kopf tragen und für Altersangaben nutzen.
 * Der Aufrufer legt ihn fest, damit Läufe reproduzierbar sind.
 */
class ReportAnalysis(private val now: () -> LocalDateTime = { LocalDateTime.now() }) : AnalysisPort {

    override val deepDoneFlag: String get() = DEEP_DONE_FLAG
    override val deepMissingFlag: String get() = DEEP_MISSING_FLAG
    override val seriesProfileKey: String get() = SERIES_PROFILE_KEY
    override val seriesProfilePoints: Int get() = SERIES_PROFILE_POINTS
    override val detailWeeksOptions: List<Int> get() = DETAIL_WEEKS_OPTIONS
    override val detailWeeksDefault: Int get() = DETAIL_WEEKS_DEFAULT

    override fun sportOf(activityType: Any?): String = Analysis.sportOf(activityType)

    override fun hasFullDepth(act: Any?): Boolean = Analysis.hasFullDepth(act)

    @Suppress("UNCHECKED_CAST")
    override fun condenseSeries(series: List<Any?>, maxPoints: Int): List<Any?> =
        Analysis.condenseSeries(series as List<Map<String, Any?>>, maxPoints)

    @Suppress("UNCHECKED_CAST")
    override fun buildQuickMarkdown(
        activities: List<Any?>,
        profile: Obj?,
        wellnessMap: Obj?,
        historyActivities: List<Any?>?,
        referenceDays: Int,
    ): String = Analysis.buildQuickMarkdown(
        activities as List<Map<String, Any?>>,
        profile,
        wellnessMap,
        historyActivities as List<Map<String, Any?>>?,
        referenceDays,
        now(),
    )

    @Suppress("UNCHECKED_CAST")
    override fun buildHistoryMarkdown(activities: List<Any?>, profile: Obj?, wellnessMap: Obj?): String =
        Analysis.buildHistoryMarkdown(activities as List<Map<String, Any?>>, profile, wellnessMap)

    @Suppress("UNCHECKED_CAST")
    override fun buildDetailMarkdown(
        activities: List<Any?>,
        profile: Obj?,
        wellnessMap: Obj?,
        historyActivities: List<Any?>?,
        referenceDays: Int,
        title: String,
        scopeNote: String,
    ): String = Analysis.buildDetailMarkdown(
        activities as List<Map<String, Any?>>,
        profile,
        wellnessMap,
        historyActivities as List<Map<String, Any?>>?,
        referenceDays,
        title,
        scopeNote,
        now(),
    )
}
