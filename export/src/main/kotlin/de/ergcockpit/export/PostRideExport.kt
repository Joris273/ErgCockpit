package de.ergcockpit.export

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.MutableObj
import de.ergcockpit.dyn.Obj
import de.ergcockpit.dyn.Py
import de.ergcockpit.plan.ExportSupport
import de.ergcockpit.report.Analysis
import java.time.LocalDate
import java.time.LocalDateTime

/** Eine Datei des Exports: Name und UTF-8-Inhalt, in der Reihenfolge des Uploads. */
data class ExportFile(val name: String, val content: String)

/**
 * Ergebnis des Knopfs „Nach dem Training" (Python: `run_one_click` plus der Dateiaufbau aus
 * `QuickView._run_quicksync_task`). Die Dateien schreibt und lädt der Aufrufer hoch.
 */
class PostRideResult(
    /** Dateien in Upload-Reihenfolge; fehlende Berichte fehlen in der Liste. */
    val files: List<ExportFile>,
    /** Cache nach dem Lauf als kompaktes JSON (wie Python: `json.dump(ensure_ascii=False)`). */
    val cacheJson: String,
    /** Der Cache war älter als Schema 2 und wurde angepasst (siehe [PostRideExport.needsMigration]). */
    val cacheMigrated: Boolean,
    /** Quick-Export-Markdown; null, wenn in den letzten 7 Tagen keine Einheit lag. */
    val quickMarkdown: String?,
    val quickCount: Long,
    val detailCount: Long,
    val skipped: Long,
    val incomplete: Long,
    val removed: Long,
    val backfilled: Long,
    val backfillPending: Long,
    val cancelled: Boolean,
    val saveFailed: Boolean,
    /** Paare möglicher Doppelaufzeichnungen (Einheiten als Objekte). */
    val duplicates: List<List<Obj>>,
    /** Fehler des Wellness-Abrufs, null wenn ok. */
    val wellnessError: String?,
    val windowIds: List<String>,
    /** Zusatz zur Abschlusszeile zum Trainingsplan, z. B. „ · Trainingsplan: 3 Workout(s), 14 Tage". */
    val planNote: String,
    /** Vollständige Einheiten der 7 Tage (Grundlage des JSON-Exports). */
    val quickActivities: List<Any?>,
    /** Wellness-Werte je Tag, wie sie in die Berichte flossen. */
    val wellnessMap: Obj,
) {
    /**
     * Abschlusszeile und Fehlerkennzeichen (Python: `one_click_summary`). [uploaded] und [errors]
     * stammen vom Drive-Abgleich des Aufrufers.
     */
    fun summary(uploaded: List<String>, errors: List<String>): Pair<String, Boolean> {
        val head = when {
            !quickMarkdown.isNullOrEmpty() -> "✓ Letzte 7 Tage: $quickCount Einheit(en)"
            cancelled && windowIds.isNotEmpty() -> "Abgebrochen – Quick-Export nicht aktualisiert"
            else -> "Keine Einheit in den letzten 7 Tagen – Quick-Export unverändert"
        }
        val parts = mutableListOf(head, "Historie + Detailarchiv ($detailCount Einheiten)")
        if (backfilled != 0L) parts += "$backfilled ältere nachgeholt"
        if (backfillPending != 0L) parts += "$backfillPending noch offen (nächster Klick)"
        if (incomplete != 0L) parts += "$incomplete ohne Sekundendaten"
        if (skipped != 0L) parts += "$skipped übersprungen"
        if (removed != 0L) parts += "$removed gelöschte entfernt"
        if (duplicates.isNotEmpty()) parts += "${duplicates.size} mögliche Doppelaufzeichnung(en)"
        if (!wellnessError.isNullOrEmpty()) parts += "ohne Erholungsdaten"
        if (saveFailed) parts += "Verlauf NICHT gespeichert"
        val text = parts.joinToString(" · ") + planNote + syncSummary(uploaded, errors)
        return Pair(text, errors.isNotEmpty() || saveFailed)
    }

    /** Protokollzeilen je Datei und je Hinweis (Python: `one_click_details`). */
    fun detailLines(uploaded: List<String>, errors: List<String>): List<String> {
        val lines = mutableListOf<String>()
        uploaded.forEach { lines += "Drive ✓ $it" }
        errors.forEach { lines += "Drive ✗ $it" }
        for ((a, b) in duplicates.map { it[0] to it[1] }) {
            lines += "Mögliche Doppelaufzeichnung: ${Py.str(a["name"])} (${Py.str(a["id"])}) und " +
                "${Py.str(b["name"])} (${Py.str(b["id"])}), Start ${Py.str(a["start_date_local"]).take(16)}"
        }
        if (!wellnessError.isNullOrEmpty()) lines += "Erholungsdaten fehlen: $wellnessError"
        return lines
    }

    private fun syncSummary(uploaded: List<String>, errors: List<String>): String = when {
        errors.isNotEmpty() -> " · Drive-Sync unvollständig (${errors.size} Fehler)"
        uploaded.isNotEmpty() -> " · Google Drive synchronisiert"
        else -> ""
    }
}

/**
 * Der Knopf „Nach dem Training" ohne Oberfläche und ohne Drive (Port von
 * `QuickView._run_quicksync_task`, `_training_plan_files` und `export_helpers`).
 *
 * Ablauf: Profil (frisch) → Trainingsplan → Cache laden und migrieren → 1-Klick-Lauf
 * (7 Tage frisch, Nachlauf, Bestwerte, Berichte) → Dateiliste. Alle Aufrufe blockieren; der
 * Aufrufer sorgt für den Hintergrund-Thread.
 *
 * @param conf die gespeicherten Einstellungen (Python: `storage.get_all()`); gelesen werden
 *   `include_wellness` (Standard an), `detail_weeks`, `plan_days_ahead`, `export_json` (Standard aus)
 *   sowie die Profilfelder für `build_profile`.
 * @param sleep Drosselung in Millisekunden; sollte dieselbe Funktion wie beim [IcuHttpApi] sein.
 */
class PostRideExport(
    private val api: IcuHttpApi,
    private val conf: Obj,
    private val sleep: (Long) -> Unit = ExportSupport.DEFAULT_SLEEP,
) {
    companion object {
        const val QUICK_MD_FILE = "gemini_quick_export.md"
        const val QUICK_JSON_FILE = "gemini_quick_export.json"
        const val HISTORY_MD_FILE = "gemini_training_history.md"
        const val DETAIL_MD_FILE = "gemini_training_details.md"
        const val PLAN_MD_FILE = "gemini_training_plan.md"

        /**
         * Muss vor [run] geprüft werden: Ist der Cache älter als Schema 2, legt der Aufrufer
         * vorher eine Sicherungskopie an (Python: `intervals_history_cache.json.pre-v2`).
         */
        fun needsMigration(cacheJson: String?): Boolean {
            if (cacheJson.isNullOrBlank()) return false
            val data = Dyn.obj(Dyn.parse(cacheJson)) ?: return false
            val schema = Dyn.obj(data["meta"])?.get("schema")
            val version = if (schema is Long) schema else 1L
            return version < ExportSupport.CACHE_SCHEMA_VERSION
        }
    }

    /**
     * Führt den Knopf aus.
     *
     * @param cacheJson bisheriger Cache, `null` wenn es noch keinen gibt. Ungültiges JSON wirft eine
     *   [IllegalArgumentException]; der Aufrufer entscheidet, ob er die Datei beiseite legt.
     * @param today Kalendertag des Laufs; @param now Zeitstempel der Berichte.
     * @param status Fortschritt (Anteil 0..1, Text), wie die App ihn anzeigt.
     * @param saveCache sichert den Cache-Stand; `false` = Speichern fehlgeschlagen.
     */
    fun run(
        cacheJson: String?,
        today: LocalDate = LocalDate.now(),
        now: LocalDateTime = LocalDateTime.now(),
        shouldCancel: () -> Boolean = { false },
        status: (Double, String) -> Unit = { _, _ -> },
        saveCache: (String) -> Boolean,
    ): PostRideResult {
        val support = ExportSupport(ReportAnalysis { now })

        // Profil frisch, Athleten-ID dazu (QuickView: build_current_profile, get_athlete_profile).
        val current = api.buildCurrentProfile(conf)
        val profile = current.profile
        val athleteId = current.athleteId

        // Trainingsplan zuerst (QuickView._training_plan_files): ein Fehler kippt den Export nicht.
        status(0.05, "Lade Trainingsplan...")
        val planFiles = mutableListOf<ExportFile>()
        val days = support.normalizePlanDays(conf["plan_days_ahead"])
        val planNote = try {
            val (markdown, count) = support.exportTrainingPlan(api, athleteId, profile, days, today, null, now)
            planFiles += ExportFile(PLAN_MD_FILE, markdown)
            " · Trainingsplan: $count Workout(s), $days Tage"
        } catch (ex: Exception) {
            " · Trainingsplan nicht aktualisiert (${IcuHttpApi.friendlyError(ex)})"
        }

        // Cache laden und migrieren (StorageService.load_cache → _migrate_cache).
        val cacheData: MutableObj = loadCache(cacheJson)
        val migrated = support.migrateCache(cacheData)
        if (migrated) saveCache(Dyn.stringify(cacheData))

        val run: MutableObj = support.runOneClick(
            api = api,
            athleteId = athleteId,
            profile = profile,
            cacheData = cacheData,
            includeWellness = if (conf.containsKey("include_wellness")) Py.truthy(conf["include_wellness"]) else true,
            detailWeeks = conf["detail_weeks"],
            shouldCancel = shouldCancel,
            statusCb = status,
            saveCb = { data -> saveCache(Dyn.stringify(data)) },
            today = today,
            throttle = ExportSupport.THROTTLE_SECONDS,
            sleep = sleep,
        )

        // Dateien wie in der App: Quick-Export, optional JSON, Historie, Detailarchiv, Plan.
        val quickMd = run["quick_md"] as? String
        val quickActivities = (run["quick_activities"] as? List<Any?>).orEmpty()
        val wellnessMap: Obj = Dyn.obj(run["wellness_map"]) ?: emptyMap()
        val files = mutableListOf<ExportFile>()
        if (!quickMd.isNullOrEmpty()) {
            files += ExportFile(QUICK_MD_FILE, quickMd)
            if (Py.truthy(conf["export_json"])) {
                val json = Analysis.buildFinalJson(
                    quickActivities.map { Dyn.obj(it) ?: emptyMap() },
                    profile,
                    wellnessMap,
                    mode = "quick",
                    now = now,
                )
                files += ExportFile(QUICK_JSON_FILE, Dyn.stringify(json, 2))
            }
        }
        (run["history_md"] as? String)?.takeIf { it.isNotEmpty() }?.let { files += ExportFile(HISTORY_MD_FILE, it) }
        (run["details_md"] as? String)?.takeIf { it.isNotEmpty() }?.let { files += ExportFile(DETAIL_MD_FILE, it) }
        files += planFiles

        @Suppress("UNCHECKED_CAST")
        val duplicates = run["duplicates"] as? List<List<Obj>>
        return PostRideResult(
            files = files,
            cacheJson = Dyn.stringify(cacheData),
            cacheMigrated = migrated,
            quickMarkdown = quickMd?.takeIf { it.isNotEmpty() },
            quickCount = run["quick_count"] as? Long ?: 0L,
            detailCount = run["detail_count"] as? Long ?: 0L,
            skipped = run["skipped"] as? Long ?: 0L,
            incomplete = run["incomplete"] as? Long ?: 0L,
            removed = run["removed"] as? Long ?: 0L,
            backfilled = run["backfilled"] as? Long ?: 0L,
            backfillPending = run["backfill_pending"] as? Long ?: 0L,
            cancelled = run["cancelled"] as? Boolean ?: false,
            saveFailed = run["save_failed"] as? Boolean ?: false,
            duplicates = duplicates.orEmpty(),
            wellnessError = run["wellness_error"] as? String,
            windowIds = (run["window_ids"] as? List<Any?>).orEmpty().map { Py.str(it) },
            planNote = planNote,
            quickActivities = quickActivities,
            wellnessMap = wellnessMap,
        )
    }

    private fun loadCache(cacheJson: String?): MutableObj {
        if (cacheJson.isNullOrBlank()) return linkedMapOf<String, Any?>("activities" to ArrayList<Any?>())
        val parsed = Dyn.obj(Dyn.parse(cacheJson))
            ?: throw IllegalArgumentException("Der Cache ist kein JSON-Objekt.")
        @Suppress("UNCHECKED_CAST")
        return Dyn.deepCopy(parsed) as MutableObj
    }
}
