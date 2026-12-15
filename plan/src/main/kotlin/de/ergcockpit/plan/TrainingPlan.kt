package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import de.ergcockpit.dyn.Py
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Schritt-Zielwerte: relativ, absolut und Kadenz, jeweils als Text. */
data class StepTargets(val relative: String, val absolute: String, val cadence: String)

/**
 * Geplante Workouts aus dem Intervals.icu-Kalender als Markdown (Port von `training_plan.py`).
 * Reine Logik ohne Netz und ohne Oberfläche.
 */
object TrainingPlan {

    const val PLAN_EVENT_CATEGORY = "WORKOUT"

    private val WEEKDAYS_DE = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")
    private val TARGET_KINDS = listOf("power", "hr", "pace")

    private val RELATIVE_UNIT_LABELS = mapOf(
        "%ftp" to "% FTP",
        "%mmp" to "% MMP",
        "%lthr" to "% LTHR",
        "%hr" to "% HFmax",
        "%pace" to "% Schwellen-Pace",
        "w" to " W",
        "bpm" to " bpm",
        "rpm" to " rpm",
    )

    private val ZONE_UNITS = mapOf("power_zone" to "power", "hr_zone" to "hr", "pace_zone" to "pace")

    private val TARGET_TYPE_LABELS = mapOf(
        "POWER" to "Leistung",
        "HR" to "Herzfrequenz",
        "PACE" to "Pace",
        "AUTO" to "automatisch",
    )

    /** Ohne Bezugsgröße: unter diesem Prozentwert gilt ein Schritt als Erholung. */
    private const val RECOVERY_THRESHOLD_PCT = 65.0

    /** Pro Bezugsgröße: (Obergrenze Erholung, Obergrenze Grundlage) in %. */
    private val STEP_INTENSITY_BANDS = mapOf(
        "%ftp" to (55.0 to 75.0),
        "%mmp" to (55.0 to 75.0),
        "%lthr" to (68.0 to 83.0),
        "%hr" to (61.0 to 75.0),
        "%pace" to (77.5 to 87.7),
    )

    // =====================================================================
    // Auswahl & Grunddaten
    // =====================================================================

    /** Nur geplante Workouts im Zeitraum [oldest, newest], chronologisch sortiert. */
    fun selectPlannedWorkouts(events: List<Any?>?, oldest: String, newest: String): List<Obj> {
        val selected = ArrayList<Obj>()
        for (raw in events.orEmpty()) {
            val event = Dyn.obj(raw) ?: continue
            if (PyText.strOrEmpty(event["category"]).uppercase() != PLAN_EVENT_CATEGORY) continue
            val date = PyText.prefix(PyText.strOrEmpty(event["start_date_local"]), 10)
            if (PyText.len(date) != 10 || PyText.cmp(oldest, date) > 0 || PyText.cmp(date, newest) > 0) continue
            selected.add(event)
        }
        return selected.sortedWith { a, b ->
            val byStart = PyText.cmp(PyText.strOrEmpty(a["start_date_local"]), PyText.strOrEmpty(b["start_date_local"]))
            if (byStart != 0) byStart else PyText.cmp(PyText.strOrEmpty(a["name"]), PyText.strOrEmpty(b["name"]))
        }
    }

    /** Text für eine Tabellenzelle: Pipes und Zeilenumbrüche würden die Tabelle zerbrechen. */
    private fun cell(value: Any?): String {
        val text = PyText.split(if (value == null) "" else Py.str(value)).joinToString(" ")
        return text.replace("|", "/").ifEmpty { "-" }
    }

    /** `_intensity_fraction`: IF als Bruchteil. Intervals.icu liefert Prozent. */
    private fun intensityFraction(raw: Any?): Double? {
        val value = PyText.safeFloat(raw) ?: return null
        return if (value > 5) value / 100.0 else value
    }

    /** Bezugswerte: Workout → Kalendereintrag → Athletenprofil. */
    private fun sportProfile(profile: Obj?, sport: String): Obj =
        Dyn.obj(Dyn.obj(profile)?.get(sport)) ?: emptyMap()

    private fun referenceValues(event: Obj, doc: Obj, profile: Obj?, sport: String): Map<String, Double?> {
        val sp = sportProfile(profile, sport)
        val profileFtp: Any? = if (sport == "running") {
            sp["run_ftp"]
        } else {
            val indoor = event["indoor"] == true || event["type"] == "VirtualRide"
            PyText.or(if (indoor) sp["ftp_indoor"] else sp["ftp_outdoor"], sp["ftp"])
        }

        fun first(vararg values: Any?): Double? {
            for (value in values) {
                val number = PyText.safeFloat(value)
                if (PyText.truthyDouble(number)) return number
            }
            return null
        }

        val refs = LinkedHashMap<String, Double?>()
        refs["ftp"] = first(doc["ftp"], event["icu_ftp"], event["ftp"], profileFtp)
        refs["lthr"] = first(doc["lthr"], event["lthr"], sp["lthr"])
        refs["max_hr"] = first(doc["max_hr"], event["max_hr"], sp["max_hr"])
        refs["threshold_speed"] = first(doc["threshold_pace"], event["threshold_pace"], sp["threshold_speed"])
        return refs
    }

    /** Zonengrenzen aus dem Profil, umgerechnet auf die Bezugswerte des Workouts. */
    private fun profileZoneBounds(profile: Obj?, sport: String, refs: Map<String, Double?>): Map<String, ZoneBounds> {
        val sp = sportProfile(profile, sport)
        val bounds = LinkedHashMap<String, ZoneBounds>()
        bounds["power"] = if (PyText.truthyDouble(refs["ftp"])) {
            PlanAnalysis.parseZoneDefinitions(sp["power_zones"], sp["power_zone_names"], refs["ftp"])
        } else {
            emptyMap()
        }
        bounds["hr"] = PlanAnalysis.parseZoneDefinitions(sp["hr_zones"], sp["hr_zone_names"])
        bounds["pace"] = if (PyText.truthyDouble(refs["threshold_speed"])) {
            PlanAnalysis.parseZoneDefinitions(sp["pace_zones"], sp["pace_zone_names"], refs["threshold_speed"])
        } else {
            emptyMap()
        }
        return bounds
    }

    // =====================================================================
    // Zielangaben
    // =====================================================================

    /** Zahl ohne überflüssige Nachkommastellen; Roh-Eingaben werden zuerst als Zahl gelesen. */
    private fun numRaw(value: Any?): String {
        val number = PyText.safeFloat(value) ?: return Py.str(value)
        return num(number)
    }

    private fun num(number: Double): String =
        if (Math.abs(number - Py.round(number).toDouble()) < 0.05) Py.fixed(number, 0) else Py.fixed(number, 1)

    /** Absolutwert in Watt oder bpm: kaufmännisch gerundet, mit Toleranz für Gleitkomma-Reste. */
    private fun whole(value: Double): String = Math.floor(value + 0.5 + 1e-9).toLong().toString()

    /** (Start, Ende) einer Zielangabe; bei Einzelwert gleich. Null ohne lesbaren Wert. */
    private fun rangeValues(spec: Any?): Pair<Double, Double>? {
        val obj = Dyn.obj(spec) ?: return null
        val value = PyText.safeFloat(obj["value"])
        if (value != null) return value to value
        val start = PyText.safeFloat(obj["start"])
        val end = PyText.safeFloat(obj["end"])
        if (start == null && end == null) return null
        return (start ?: end!!) to (end ?: start!!)
    }

    private fun joinRange(start: String, end: String, ramp: Boolean): String {
        if (start == end) return start
        return if (ramp) "$start→$end" else "$start–$end"
    }

    private fun formatRelative(spec: Obj, ramp: Boolean): String {
        val (start, end) = rangeValues(spec) ?: return ""
        val units = PyText.strOrEmpty(spec["units"]).lowercase()
        if (ZONE_UNITS.containsKey(units)) return joinRange("Z${num(start)}", "Z${num(end)}", ramp)
        val label = RELATIVE_UNIT_LABELS[units] ?: if (Py.truthy(spec["units"])) " ${Py.str(spec["units"])}" else ""
        return joinRange(num(start), num(end), ramp) + label
    }

    /** Pace-Angabe (m/s → min/km); leer ohne Geschwindigkeit. */
    private fun paceStr(speed: Any?): String = if (Py.truthy(speed)) PlanAnalysis.fmtPace(PlanAnalysis.speedToPace(speed)) else ""

    private fun formatAbsolute(
        kind: String,
        spec: Obj,
        resolved: Any?,
        refs: Map<String, Double?>,
        bounds: Map<String, ZoneBounds>,
        ramp: Boolean,
    ): String {
        val units = PyText.strOrEmpty(spec["units"]).lowercase()
        val range = rangeValues(spec)

        val zoneKind = ZONE_UNITS[units]
        if (zoneKind != null) {
            if (range == null) return ""
            val (start, end) = range
            val zoneBounds = bounds[zoneKind].orEmpty()
            val unit = when (zoneKind) {
                "power" -> "W"
                "hr" -> "bpm"
                else -> "s/km"
            }
            val lowZone = zoneBounds["Z${Py.round(minOf(start, end))}"]
            val highZone = zoneBounds["Z${Py.round(maxOf(start, end))}"]
            if (lowZone == null || highZone == null) return ""
            return PlanAnalysis.formatZoneValues(lowZone[0] as Double?, highZone[1] as Double?, unit)
        }

        // Von Intervals.icu bereits aufgelöste Werte haben Vorrang.
        val resolvedRange = if (kind == "power" || kind == "hr") rangeValues(resolved) else null
        if (resolvedRange != null) {
            val unit = if (kind == "power") " W" else " bpm"
            return joinRange(whole(resolvedRange.first), whole(resolvedRange.second), ramp) + unit
        }

        if (range == null) return ""
        val (start, end) = range

        when (kind) {
            "power" -> {
                if (units == "w") return joinRange(whole(start), whole(end), ramp) + " W"
                val ftp = refs["ftp"]
                if (units == "%ftp" && PyText.truthyDouble(ftp)) {
                    return joinRange(whole(start / 100.0 * ftp!!), whole(end / 100.0 * ftp), ramp) + " W"
                }
            }
            "hr" -> {
                if (units == "bpm") return joinRange(whole(start), whole(end), ramp) + " bpm"
                val base = when (units) {
                    "%lthr" -> refs["lthr"]
                    "%hr" -> refs["max_hr"]
                    else -> null
                }
                if (PyText.truthyDouble(base)) {
                    return joinRange(whole(start / 100.0 * base!!), whole(end / 100.0 * base), ramp) + " bpm"
                }
            }
            "pace" -> {
                val speed = refs["threshold_speed"]
                if (units == "%pace" && PyText.truthyDouble(speed)) {
                    return joinRange(paceStr(speed!! * start / 100.0), paceStr(speed * end / 100.0), ramp)
                }
            }
        }
        return ""
    }

    /** Relative und absolute Ziele eines Schritts, dazu die Kadenz. */
    fun formatStepTargets(step: Obj, refs: Map<String, Double?>, bounds: Map<String, ZoneBounds>): StepTargets {
        val ramp = Py.truthy(step["ramp"])
        val relative = ArrayList<String>()
        val absolute = ArrayList<String>()
        for (kind in TARGET_KINDS) {
            val spec = Dyn.obj(step[kind]) ?: continue
            val rel = formatRelative(spec, ramp)
            if (rel.isNotEmpty()) relative.add(rel)
            val abs = formatAbsolute(kind, spec, step["_$kind"], refs, bounds, ramp)
            if (abs.isNotEmpty()) absolute.add(abs)
        }
        var cadence = ""
        val cad = Dyn.obj(step["cadence"])
        if (cad != null) {
            val range = rangeValues(cad)
            if (range != null) cadence = joinRange(num(range.first), num(range.second), ramp) + " rpm"
        }
        return StepTargets(relative.joinToString(" · "), absolute.joinToString(" · "), cadence)
    }

    /** Höchster relativer Zielwert in Prozent der Schwelle, für die Einordnung. */
    fun stepPercent(step: Obj): Double? = stepPercentWithUnit(step).first

    /** (Prozentwert, Einheit) des ersten relativen Ziels; sonst (null, null). */
    private fun stepPercentWithUnit(step: Obj): Pair<Double?, String?> {
        for (kind in TARGET_KINDS) {
            val spec = Dyn.obj(step[kind])
            val units = if (spec != null) PyText.strOrEmpty(spec["units"]).lowercase() else ""
            if (units.startsWith("%")) {
                val range = rangeValues(spec)
                if (range != null) return maxOf(range.first, range.second) to units
            }
        }
        return null to null
    }

    /** Erholung / Grundlage / Belastung je nach Bezugsgröße. */
    fun stepIntensityLabel(percent: Double, units: String): String {
        val band = STEP_INTENSITY_BANDS[units.lowercase()]
            ?: return if (percent < RECOVERY_THRESHOLD_PCT) "Erholung" else "Belastung"
        val (recoveryUp, enduranceUp) = band
        if (percent <= recoveryUp) return "Erholung"
        if (percent <= enduranceUp) return "Grundlage"
        return "Belastung"
    }

    private fun stepLabel(step: Obj): String {
        if (Py.truthy(step["warmup"])) return "Warm-up"
        if (Py.truthy(step["cooldown"])) return "Cool-down"
        if (Py.truthy(step["freeride"])) return "Freie Fahrt"
        if (Py.truthy(step["maxeffort"])) return "Maximalbelastung"
        val label = if (Py.truthy(step["ramp"])) "Rampe" else null
        val (percent, units) = stepPercentWithUnit(step)
        if (percent != null) {
            val kind = stepIntensityLabel(percent, units.orEmpty())
            return if (label != null) "$label ($kind)" else kind
        }
        return label ?: "Abschnitt"
    }

    // =====================================================================
    // Schrittfolge
    // =====================================================================

    /** Dauer eines Schritts in Sekunden inklusive aller Wiederholungen; null, wenn unbekannt. */
    fun stepDuration(step: Obj): Long? {
        val children = step["steps"]
        if (children is List<*> && children.isNotEmpty()) {
            var total = 0L
            for (child in children) {
                val childObj = Dyn.obj(child) ?: return null
                val childDur = stepDuration(childObj) ?: return null
                total += childDur
            }
            val reps = PyText.safeInt(step["reps"]).let { if (it == null || it == 0L) 1L else it }
            return total * reps
        }
        return PyText.safeInt(step["duration"])
    }

    /** Kompakte Dauer: 30s, 8min, 2:30min, 1h15min — oder Distanz bei Streckenschritten. */
    fun fmtStepLength(seconds: Long?, distance: Any? = null): String {
        if (seconds == null) {
            val dist = PyText.safeFloat(distance)
            if (PyText.truthyDouble(dist)) {
                return if (dist!! >= 1000) "${Py.fixed(dist / 1000.0, 2)} km" else "${Py.fixed(dist, 0)} m"
            }
            return "-"
        }
        if (seconds < 60) return "${seconds}s"
        val hours = Math.floorDiv(seconds, 3600L)
        val rest = Math.floorMod(seconds, 3600L)
        val minutes = Math.floorDiv(rest, 60L)
        val secs = Math.floorMod(rest, 60L)
        if (hours != 0L) {
            return if (minutes != 0L) "${hours}h${PyText.pad2(minutes)}min" else "${hours}h"
        }
        return if (secs != 0L) "$minutes:${PyText.pad2(secs)}min" else "${minutes}min"
    }

    /** Uhrzeit für die Startspalte: h:mm:ss, „-" ohne Zeitangabe. */
    fun fmtClock(seconds: Long?): String {
        if (seconds == null) return "-"
        val minutesTotal = Math.floorDiv(seconds, 60L)
        val secs = Math.floorMod(seconds, 60L)
        val hours = Math.floorDiv(minutesTotal, 60L)
        val minutes = Math.floorMod(minutesTotal, 60L)
        return "$hours:${PyText.pad2(minutes)}:${PyText.pad2(secs)}"
    }

    /** Wiederholungszahl wie in Python: fehlend oder 0 → 1. */
    private fun repsOf(step: Obj): Long = PyText.safeInt(step["reps"]).let { if (it == null || it == 0L) 1L else it }

    /**
     * Macht aus der verschachtelten Schrittfolge eine flache Liste von Zeilen. Wiederholungsblöcke
     * erscheinen als eigene Zeile mit Gesamtdauer, ihre Schritte folgen mit Nummern wie „2.1".
     */
    fun flattenWorkoutSteps(
        steps: List<Any?>?,
        refs: Map<String, Double?>,
        bounds: Map<String, ZoneBounds> = emptyMap(),
        prefix: String = "",
        startSec: Long? = 0L,
        depth: Int = 0,
    ): List<Obj> {
        val rows = ArrayList<Obj>()
        var cursor: Long? = startSec
        var number = 0

        for (raw in steps.orEmpty()) {
            val step = Dyn.obj(raw) ?: continue
            number += 1
            val labelNo = "$prefix$number"
            val noteParts = ArrayList<String>()
            if (Py.truthy(step["text"])) noteParts.add(Py.str(step["text"]))
            if (Py.truthy(step["until_lap_press"])) noteParts.add("bis Rundentaste")

            val children = step["steps"]
            if (children is List<*> && children.isNotEmpty()) {
                val reps = repsOf(step)
                val total = stepDuration(step)
                val oneRound = if (total != null && reps != 0L) Math.floorDiv(total, reps) else null
                if (reps > 1 && PyText.truthyLong(oneRound)) {
                    noteParts.add(0, "je Durchgang ${fmtStepLength(oneRound)}")
                }
                val row = LinkedHashMap<String, Any?>()
                row["number"] = labelNo
                row["start_sec"] = cursor
                row["depth"] = depth.toLong()
                row["is_block"] = true
                row["label"] = if (reps > 1) "${reps}× Wiederholung" else "Block"
                row["reps"] = reps
                row["length"] = fmtStepLength(total)
                row["relative"] = ""
                row["absolute"] = ""
                row["cadence"] = ""
                row["note"] = noteParts.joinToString("; ")
                rows.add(row)
                rows.addAll(flattenWorkoutSteps(children as List<Any?>, refs, bounds, "$labelNo.", cursor, depth + 1))
                val current = cursor
                cursor = if (current != null && total != null) current + total else null
                continue
            }

            val duration = PyText.safeInt(step["duration"])
            val targets = formatStepTargets(step, refs, bounds)
            val row = LinkedHashMap<String, Any?>()
            row["number"] = labelNo
            row["start_sec"] = cursor
            row["depth"] = depth.toLong()
            row["is_block"] = false
            row["label"] = stepLabel(step)
            row["reps"] = 1L
            row["length"] = fmtStepLength(duration, step["distance"])
            row["relative"] = targets.relative
            row["absolute"] = targets.absolute
            row["cadence"] = targets.cadence
            row["note"] = noteParts.joinToString("; ")
            rows.add(row)
            val current = cursor
            cursor = if (current != null && duration != null) current + duration else null
        }
        return rows
    }

    /** Einzeiler für die Übersicht, etwa `10min 125→188 W · 3× (8min 263 W / 4min 138 W)`. */
    fun compactStructure(
        steps: List<Any?>?,
        refs: Map<String, Double?>,
        bounds: Map<String, ZoneBounds> = emptyMap(),
    ): String {
        val parts = ArrayList<String>()
        for (raw in steps.orEmpty()) {
            val step = Dyn.obj(raw) ?: continue
            val children = step["steps"]
            if (children is List<*> && children.isNotEmpty()) {
                val inner = compactStructure(children as List<Any?>, refs, bounds).replace(" · ", " / ")
                val reps = repsOf(step)
                parts.add(if (reps > 1) "${reps}× ($inner)" else "($inner)")
                continue
            }
            val targets = formatStepTargets(step, refs, bounds)
            var target = if (targets.absolute.isNotEmpty()) targets.absolute else targets.relative
            if (Py.truthy(step["freeride"]) && target.isEmpty()) target = "frei"
            val length = fmtStepLength(PyText.safeInt(step["duration"]), step["distance"])
            parts.add(PyText.strip("$length $target"))
        }
        return parts.joinToString(" · ")
    }

    // =====================================================================
    // Einzelnes Workout
    // =====================================================================

    /** Bereitet einen Kalendereintrag für den Bericht auf. */
    fun extractPlannedWorkout(event: Obj, profile: Obj? = null): Obj {
        val doc: Obj = Dyn.obj(event["workout_doc"]) ?: emptyMap()
        val sport = PlanAnalysis.sportOf(event["type"])
        val refs = referenceValues(event, doc, profile, sport)
        val bounds = profileZoneBounds(profile, sport, refs)
        val steps: List<Any?> = (doc["steps"] as? List<Any?>) ?: emptyList()

        val start = PyText.strOrEmpty(event["start_date_local"])
        val date = PyText.prefix(start, 10)
        val weekday = PyText.parseIsoDate(date)?.let { WEEKDAYS_DE[it.dayOfWeek.value - 1] } ?: ""
        val clock = PyText.slice(start, 11, 16)
        val timeOfDay = if (PyText.len(start) >= 16 && clock != "00:00") clock else ""

        val durationSec: Long? = run {
            val moving = PyText.safeInt(event["moving_time"])
            if (PyText.truthyLong(moving)) return@run moving
            val docDuration = PyText.safeInt(doc["duration"])
            if (PyText.truthyLong(docDuration)) return@run docDuration
            if (steps.isNotEmpty()) stepDuration(linkedMapOf<String, Any?>("steps" to steps)) else null
        }

        val joules = PyText.safeFloat(event["joules"])
        val description = PyText.strip(PyText.strOrEmpty(PyText.or(event["description"], doc["description"])))
        val zoneTimes = linkedMapOf(
            "power" to PlanAnalysis.parseZoneTimes(doc["zoneTimes"]),
            "hr" to PlanAnalysis.parseZoneTimes(doc["hrZoneTimes"]),
            "pace" to PlanAnalysis.parseZoneTimes(doc["paceZoneTimes"]),
        )
        val distanceEvent = PyText.safeFloat(event["distance"])
        val distance = if (PyText.truthyDouble(distanceEvent)) distanceEvent else PyText.safeFloat(doc["distance"])
        val tagsRaw = PyText.or(event["tags"], emptyList<Any?>())
        val tags = (tagsRaw as? List<*>).orEmpty().filter { Py.truthy(it) }.map { Py.str(it) }
        val sp = sportProfile(profile, sport)
        val zoneNames = LinkedHashMap<String, Any?>()
        for (key in listOf("power", "hr", "pace")) zoneNames[key] = sp["${key}_zone_names"]

        val result = LinkedHashMap<String, Any?>()
        result["id"] = PyText.strOrEmpty(event["id"])
        result["date"] = date
        result["weekday"] = weekday
        result["time"] = timeOfDay
        result["sport"] = sport
        result["type"] = PyText.strOrEmpty(event["type"])
        result["name"] = if (Py.truthy(event["name"])) Py.str(event["name"]) else "Unbenanntes Workout"
        result["description"] = description
        result["indoor"] = event["indoor"] as? Boolean
        result["duration_sec"] = durationSec
        result["distance_m"] = distance
        result["training_load"] = PyText.safeInt(event["icu_training_load"])
        result["intensity_factor"] = intensityFraction(event["icu_intensity"])
        result["work_kj"] = if (PyText.truthyDouble(joules)) Py.round(joules!! / 1000.0) else null
        result["target"] = PyText.strOrEmpty(PyText.or(event["target"], doc["target"])).uppercase()
        result["tags"] = tags
        result["refs"] = refs
        result["bounds"] = bounds
        result["zone_names"] = zoneNames
        result["steps"] = flattenWorkoutSteps(steps, refs, bounds)
        result["structure"] = compactStructure(steps, refs, bounds)
        result["zone_times"] = zoneTimes.filterValues { it.isNotEmpty() }
        return result
    }

    // =====================================================================
    // Markdown
    // =====================================================================

    /** `_fmt_refs`: Bezugswerte in einer Zeile, „-" ohne Angaben. */
    private fun fmtRefs(refs: Map<String, Any?>, sport: String): String {
        val parts = ArrayList<String>()
        if (Py.truthy(refs["ftp"])) {
            parts.add("${if (sport == "running") "Lauf-FTP" else "FTP"} ${numRaw(refs["ftp"])} W")
        }
        if (Py.truthy(refs["lthr"])) parts.add("LTHR ${numRaw(refs["lthr"])} bpm")
        if (Py.truthy(refs["max_hr"])) parts.add("HFmax ${numRaw(refs["max_hr"])} bpm")
        if (sport == "running" && Py.truthy(refs["threshold_speed"])) {
            parts.add("Schwellen-Pace ${paceStr(refs["threshold_speed"])}")
        }
        return if (parts.isEmpty()) "-" else parts.joinToString(" · ")
    }

    private fun orDash(value: Any?): String = if (Py.truthy(value)) Py.str(value) else "-"

    private fun readingGuide(): List<String> = listOf(
        "\n## 🧭 Lesehilfe für die Analyse\n",
        "- Diese Datei ist das **Soll**: die im Intervals.icu-Kalender geplanten Workouts. " +
            "Das **Ist** steht in `gemini_quick_export.md` (einzelne Einheiten) und " +
            "`gemini_training_history.md` (Langzeit-Entwicklung).",
        "- **Ziel relativ** ist die Vorgabe des Plans (z. B. % FTP, % LTHR, Zone). " +
            "**Ziel absolut** ist daraus mit den angegebenen Bezugswerten berechnet — so lässt " +
            "sich der Plan direkt mit gefahrenen Watt, Herzfrequenzen und Pace vergleichen.",
        "- **TSS / IF** sind die von Intervals.icu geschätzten Planwerte der Einheit.",
        "- Bei **Wiederholungen** steht die Gesamtdauer des Blocks in der Blockzeile; die " +
            "Startzeiten der Unterschritte gelten für den ersten Durchgang.",
    )

    @Suppress("UNCHECKED_CAST")
    private fun zoneTimeLines(workout: Obj): List<String> {
        val md = ArrayList<String>()
        val titles = listOf(
            Triple("power", "Leistungs-Zonen", "W"),
            Triple("hr", "Herzfrequenz-Zonen", "bpm"),
            Triple("pace", "Pace-Zonen", "s/km"),
        )
        val zoneNames: Obj = Dyn.obj(workout["zone_names"]) ?: emptyMap()
        val zoneTimes: Obj = Dyn.obj(workout["zone_times"]) ?: emptyMap()
        val boundsAll: Obj = Dyn.obj(workout["bounds"]) ?: emptyMap()
        for ((key, title, unit) in titles) {
            val zones = zoneTimes[key] as? Map<String, Long> ?: continue
            if (zones.isEmpty()) continue
            val exclusive = PlanAnalysis.exclusiveZoneTimes(zones)
            val total = exclusive.values.sum()
            if (total <= 0L) continue
            val bounds = PlanAnalysis.applyZoneNames(
                (boundsAll[key] as? Map<String, List<Any?>>).orEmpty(),
                zoneNames[key],
            )
            md.add("#### Geplante Zeit in $title")
            md.add("| Zone | Bereich | Dauer | Anteil |")
            md.add("| :--- | :--- | :--- | :--- |")
            for ((zoneId, secs) in exclusive) {
                if (secs == 0L) continue
                val range = PlanAnalysis.formatZoneRange(bounds, zoneId, unit).ifEmpty { "-" }
                md.add(
                    "| ${PlanAnalysis.zoneLabel(bounds, zoneId)} | $range " +
                        "| ${PlanAnalysis.formatDuration(secs)} | ${Py.fixed(secs.toDouble() / total.toDouble() * 100, 0)} % |",
                )
            }
            for ((zoneId, secs) in PlanAnalysis.overlappingZoneTimes(zones)) {
                if (secs == 0L) continue
                md.add(
                    "| *$zoneId (überlappt)* | *innerhalb der Zonen oben* " +
                        "| ${PlanAnalysis.formatDuration(secs)} | ${Py.fixed(secs.toDouble() / total.toDouble() * 100, 0)} % |",
                )
            }
            md.add("")
        }
        return md
    }

    private fun workoutMarkdown(idx: Int, workout: Obj): List<String> {
        val sport = Py.str(workout["sport"])
        val sportLabel = if (sport == "running") "🏃 Lauf" else "🚴 Rad"
        var whenText = PyText.strip("${Py.str(workout["weekday"])} ${Py.str(workout["date"])}")
        if (Py.truthy(workout["time"])) whenText += ", ${Py.str(workout["time"])} Uhr"

        val md = ArrayList<String>()
        md.add("## $sportLabel Workout $idx: ${cell(workout["name"])} ($whenText)")
        md.add(
            "*Kalender-ID: `${orDash(workout["id"])}` | Typ: ${orDash(workout["type"])} " +
                "| Quelle: Intervals.icu-Kalender*\n",
        )

        val indoor = workout["indoor"] as? Boolean
        val environment = when (indoor) {
            true -> "Indoor"
            false -> "Outdoor"
            null -> "-"
        }
        val dist = PyText.safeFloat(workout["distance_m"])
        val ifValue = PyText.safeFloat(workout["intensity_factor"])
        val durationSec = PyText.safeInt(workout["duration_sec"])

        md.add("| Merkmal | Wert | Merkmal | Wert |")
        md.add("| :--- | :--- | :--- | :--- |")
        val durationText = if (PyText.truthyLong(durationSec)) PlanAnalysis.formatDuration(durationSec) else "-"
        val distText = if (PyText.truthyDouble(dist)) "${Py.fixed(dist!! / 1000.0, 1)} km" else "-"
        md.add("| **Geplante Dauer** | $durationText | **Distanz** | $distText |")
        val ifText = if (ifValue != null) Py.fixed(ifValue, 2) else "-"
        md.add("| **Geplanter TSS** | ${orDash(workout["training_load"])} | **Geplanter IF** | $ifText |")
        val work = if (Py.truthy(workout["work_kj"])) "${Py.str(workout["work_kj"])} kJ" else "-"
        md.add("| **Arbeit** | $work | **Umgebung** | $environment |")
        val targetRaw = PyText.strOrEmpty(workout["target"])
        val target = TARGET_TYPE_LABELS[targetRaw] ?: if (targetRaw.isNotEmpty()) targetRaw else "-"
        @Suppress("UNCHECKED_CAST")
        val refs = (Dyn.obj(workout["refs"]) ?: emptyMap())
        md.add("| **Zielvorgabe** | $target | **Bezugswerte** | ${fmtRefs(refs, sport)} |")
        val tags = workout["tags"] as? List<*>
        if (tags != null && tags.isNotEmpty()) {
            md.add("| **Tags** | ${cell(tags.joinToString(", ") { Py.str(it) })} | | |")
        }
        md.add("")

        if (Py.truthy(workout["structure"])) md.add("**Struktur kompakt:** ${Py.str(workout["structure"])}\n")

        if (Py.truthy(workout["description"])) {
            md.add("### 📝 Beschreibung (wie im Kalender)")
            md.add("```text")
            md.add(Py.str(workout["description"]).replace("```", "'''"))
            md.add("```\n")
        }

        val steps = (workout["steps"] as? List<*>).orEmpty().mapNotNull { Dyn.obj(it) }
        if (steps.isNotEmpty()) {
            md.add("### ⏱ Ablauf (${steps.count { it["is_block"] != true }} Schritte)")
            md.add("| # | Start | Abschnitt | Dauer | Ziel relativ | Ziel absolut | Kadenz | Hinweis |")
            md.add("| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |")
            for (row in steps) {
                val depth = PyText.safeInt(row["depth"]) ?: 0L
                val indent = "↳ ".repeat(depth.toInt())
                val isBlock = row["is_block"] == true
                val rowLabel = Py.str(row["label"]).let { if (isBlock) "**$it**" else it }
                md.add(
                    "| ${Py.str(row["number"])} | ${fmtClock(PyText.safeInt(row["start_sec"]))} | $indent$rowLabel " +
                        "| ${Py.str(row["length"])} | ${cell(row["relative"])} | ${cell(row["absolute"])} " +
                        "| ${cell(row["cadence"])} | ${cell(row["note"])} |",
                )
            }
            md.add("")
        } else {
            md.add("*Kein strukturierter Ablauf hinterlegt — maßgeblich ist die Beschreibung oben.*\n")
        }

        md.addAll(zoneTimeLines(workout))
        md.add("---\n")
        return md
    }

    /**
     * Markdown-Dossier der geplanten Workouts. Auch ohne Workouts entsteht eine Datei mit Hinweis.
     * [generatedAt] ist der Zeitstempel im Kopf (Python: `datetime.now()`).
     */
    fun buildPlanMarkdown(
        workouts: List<Obj>,
        profile: Obj?,
        oldest: String,
        newest: String,
        generatedAt: LocalDateTime = LocalDateTime.now(),
    ): String {
        val generated = String.format(
            "%04d-%02d-%02d %02d:%02d",
            generatedAt.year, generatedAt.monthValue, generatedAt.dayOfMonth, generatedAt.hour, generatedAt.minute,
        )
        val startDay = PyText.parseIsoDate(oldest)
        val endDay = PyText.parseIsoDate(newest)
        val days: Long? = if (startDay != null && endDay != null) ChronoUnit.DAYS.between(startDay, endDay) + 1 else null
        val span = "$oldest bis $newest" + if (PyText.truthyLong(days)) " ($days Tage)" else ""

        val md = ArrayList<String>()
        md.add("# 📅 Intervals.icu Trainingsplan (geplante Workouts für KI & NotebookLM)")
        md.add("*Generiert am: $generated | Zeitraum: $span | Geplante Workouts: ${workouts.size}*")
        md.addAll(readingGuide())

        val cyc: Obj = Dyn.obj(Dyn.obj(profile)?.get("cycling")) ?: emptyMap()
        val run: Obj = Dyn.obj(Dyn.obj(profile)?.get("running")) ?: emptyMap()
        md.add("\n## 👤 Bezugswerte aus dem Athletenprofil\n")
        md.add("*Gelten für Workouts, die selbst keine Bezugswerte mitbringen.*\n")
        val weight = PyText.or(cyc["weight_kg"], run["weight_kg"])
        if (Py.truthy(weight)) {
            val body: Obj = Dyn.obj(Dyn.obj(profile)?.get("body")) ?: emptyMap()
            val stand = if (Py.truthy(body["weight_date"])) " (Stand ${Py.str(body["weight_date"])})" else ""
            md.add("- **Gewicht**: ${Py.fixed(weight as Number, 1)} kg$stand")
        }
        val ftpParts = ArrayList<String>()
        for ((label, value) in listOf("FTP draussen" to cyc["ftp_outdoor"], "FTP drinnen" to cyc["ftp_indoor"])) {
            if (Py.truthy(value)) {
                val perKg = if (Py.truthy(weight)) {
                    " (${Py.fixed(Py.num(value)!! / Py.num(weight)!!, 2)} W/kg)"
                } else {
                    ""
                }
                ftpParts.add("$label ${numRaw(value)} W$perKg")
            }
        }
        if (ftpParts.isNotEmpty()) {
            val rest = fmtRefs(mapOf("lthr" to cyc["lthr"], "max_hr" to cyc["max_hr"]), "cycling")
            md.add("- **Rad**: ${ftpParts.joinToString(" · ")}" + if (rest != "-") " · $rest" else "")
        } else {
            md.add(
                "- **Rad**: " + fmtRefs(
                    mapOf("ftp" to cyc["ftp"], "lthr" to cyc["lthr"], "max_hr" to cyc["max_hr"]),
                    "cycling",
                ),
            )
        }
        md.add(
            "- **Lauf**: " + fmtRefs(
                mapOf(
                    "ftp" to run["run_ftp"],
                    "lthr" to run["lthr"],
                    "max_hr" to run["max_hr"],
                    "threshold_speed" to run["threshold_speed"],
                ),
                "running",
            ),
        )
        md.add("\n---\n")

        if (workouts.isEmpty()) {
            md.add("> **Keine geplanten Workouts** zwischen $oldest und $newest im Intervals.icu-Kalender.\n")
            return md.joinToString("\n") + "\n"
        }

        md.add("## 🗓 Übersicht\n")
        md.add("| # | Datum | Tag | Sport | Workout | Dauer | TSS | IF | Struktur |")
        md.add("| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |")
        for ((i, workout) in workouts.withIndex()) {
            val sportLabel = if (workout["sport"] == "running") "🏃 Lauf" else "🚴 Rad"
            val durationSec = PyText.safeInt(workout["duration_sec"])
            val durationText = if (PyText.truthyLong(durationSec)) PlanAnalysis.formatDuration(durationSec) else "-"
            val ifValue = PyText.safeFloat(workout["intensity_factor"])
            val ifText = if (ifValue != null) Py.fixed(ifValue, 2) else "-"
            md.add(
                "| ${i + 1} | ${Py.str(workout["date"])} | ${Py.str(workout["weekday"])} | $sportLabel " +
                    "| ${cell(workout["name"])} | $durationText | ${orDash(workout["training_load"])} " +
                    "| $ifText | ${cell(workout["structure"])} |",
            )
        }
        md.add("\n---\n")

        for ((i, workout) in workouts.withIndex()) {
            md.addAll(workoutMarkdown(i + 1, workout))
        }

        return md.joinToString("\n") + "\n"
    }
}
