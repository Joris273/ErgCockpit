package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Wandelt geplante Workouts aus dem Intervals.icu-Kalender (`/events?resolve=true`) in das
 * App-Modell.
 *
 * Aufbau des `workout_doc`: `steps` mit `duration` (s) und Zielangaben `power`, `hr`, `cadence`,
 * jeweils als `value` oder `start`/`end` mit `units` (`%ftp`, `w`, `power_zone`, `%lthr`, `%hr`,
 * `bpm`, `hr_zone`, `rpm`). Wiederholungen sind Schritte mit `reps` und verschachtelten `steps`.
 * Mit `resolve=true` liefert Intervals.icu zusätzlich aufgelöste Absolutwerte in `_power`/`_hr`.
 */
object IcuWorkoutParser {

    private val CYCLING_TYPES = setOf("ride", "virtualride", "gravelride", "mountainbikeride", "trackride")

    /** Liefert das Workout eines Kalendereintrags oder `null`, wenn er kein Rad-Workout mit Schritten ist. */
    fun parseEvent(event: JsonObject, athlete: AthleteProfile): Workout? {
        if (!event.string("category").equals("WORKOUT", ignoreCase = true)) return null
        val type = event.string("type")
        if (type != null && type.lowercase() !in CYCLING_TYPES) return null
        val doc = event["workout_doc"] as? JsonObject ?: return null
        val id = event.string("id") ?: return null
        return parseDoc(
            doc = doc,
            id = "icu-$id",
            name = event.string("name")?.ifBlank { null } ?: "Workout",
            description = event.string("description").orEmpty(),
            plannedDate = event.string("start_date_local")?.take(10),
            athlete = athlete,
        )
    }

    fun parseDoc(
        doc: JsonObject,
        id: String,
        name: String,
        description: String,
        plannedDate: String?,
        athlete: AthleteProfile,
    ): Workout? {
        val raw = doc["steps"] as? JsonArray ?: return null
        val steps = ArrayList<WorkoutStep>()
        val walk = Walk(athlete, hintsFor(raw, description), steps)
        for (element in raw) flatten(element, "", null, walk)
        if (steps.isEmpty()) return null
        // Das workout_doc trägt die reine Zielbeschreibung; der Kalendereintrag enthält zusätzlich den Workout-Text
        val goal = doc.string("description")?.trim()?.takeIf { it.isNotEmpty() } ?: description.trim()
        // Befund H5: dieselben Grenzen wie bei Dateien (Dauer, Gesamtdauer, Leistung)
        return ImportLimits.check(Workout(id, name, goal, steps, WorkoutSource.INTERVALS_ICU, plannedDate))
    }

    /** Zustand eines Durchlaufs durch den Schrittbaum; [nextLeaf] zählt die Blätter in Dokumentreihenfolge. */
    private class Walk(val athlete: AthleteProfile, val hints: List<StepHint>?, val out: MutableList<WorkoutStep>) {
        var nextLeaf = 0
    }

    /** Bemerkung und Abschnitt eines Schritts, gelesen aus dem Workout-Text des Kalendereintrags. */
    internal data class StepHint(val cue: String?, val section: String?)

    private val REPS_SUFFIX = Regex("""\s+\d+\s*x$""", RegexOption.IGNORE_CASE)
    private val TARGET_TOKEN = Regex("""^(\d.*|ramp|freeride|maxeffort)$""", RegexOption.IGNORE_CASE)
    private const val MAX_SECTION_LENGTH = 60

    /**
     * Liest aus dem Workout-Text (Zeilen `- Bemerkung 2m 90% 90rpm` unter Abschnittsüberschriften) je
     * Schrittzeile die Bemerkung und die Überschrift. Das `workout_doc` verliert manche Bemerkungen (etwa
     * wenn sie eine Zonenangabe enthalten) und kennt Überschriften nur bei Wiederholungen.
     */
    internal fun descriptionHints(description: String): List<StepHint> {
        val out = ArrayList<StepHint>()
        var section: String? = null
        var header: String? = null
        var blank = false
        for (raw in description.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> blank = true
                line.startsWith("-") -> {
                    if (header != null) {
                        section = header.replace(REPS_SUFFIX, "").trim().takeIf { it.isNotEmpty() && it.length <= MAX_SECTION_LENGTH }
                        header = null
                    } else if (blank) {
                        section = null
                    }
                    blank = false
                    val cue = line.trimStart('-').trim().split(Regex("""\s+"""))
                        .takeWhile { !TARGET_TOKEN.matches(it) }.joinToString(" ").takeIf { it.isNotEmpty() }
                    out += StepHint(cue, section)
                }
                else -> {
                    header = line
                    blank = false
                }
            }
        }
        return out
    }

    /**
     * Hinweise aus dem Workout-Text, aber nur, wenn er sicher zum Schrittbaum passt: gleiche Zahl von
     * Schrittzeilen und Blättern, und jede im `workout_doc` vorhandene Bemerkung stimmt überein.
     */
    private fun hintsFor(steps: JsonArray, description: String): List<StepHint>? {
        if (description.isBlank()) return null
        val texts = ArrayList<String?>()
        fun collect(element: JsonElement) {
            val step = element as? JsonObject ?: return
            val children = step["steps"] as? JsonArray
            if (children != null && children.isNotEmpty()) children.forEach(::collect) else texts += step.string("text")?.trim()?.takeIf { it.isNotEmpty() }
        }
        steps.forEach(::collect)
        val hints = descriptionHints(description)
        if (hints.size != texts.size) return null
        val consistent = texts.indices.all { i -> texts[i] == null || texts[i].equals(hints[i].cue, ignoreCase = true) }
        return hints.takeIf { consistent }
    }

    private fun flatten(element: JsonElement, suffix: String, section: String?, walk: Walk) {
        val step = element as? JsonObject ?: return
        val athlete = walk.athlete
        val out = walk.out
        val children = step["steps"] as? JsonArray
        if (children != null && children.isNotEmpty()) {
            val reps = (step.number("reps")?.takeIf { it.isFinite() }?.roundToInt() ?: 1).coerceIn(1, ImportLimits.MAX_REPEAT)
            val blockSection = step.string("text")?.replace(REPS_SUFFIX, "")?.trim()?.takeIf { it.isNotEmpty() } ?: section
            val firstLeaf = walk.nextLeaf
            for (r in 1..reps) {
                // jede Wiederholung durchläuft dieselben Blätter des Dokuments
                walk.nextLeaf = firstLeaf
                val label = if (reps > 1) " $r/$reps" else suffix
                for (child in children) flatten(child, label, blockSection, walk)
            }
            return
        }
        val hint = walk.hints?.getOrNull(walk.nextLeaf++)
        val duration = step.number("duration")?.roundToInt() ?: return
        if (duration <= 0) return
        // Befund H5: verschachtelte Wiederholungen multiplizieren sich; vor dem Ausrollen ins Unendliche abbrechen
        if (out.size >= ImportLimits.MAX_STEPS) throw WorkoutParseException("Zu viele Abschnitte (höchstens ${ImportLimits.MAX_STEPS})")

        val ramp = step.bool("ramp")
        val free = step.bool("freeride") || step.bool("maxeffort")
        val power = if (free) null else powerRange(step, athlete, ramp)
        val hr = hrRange(step, athlete)
        val cadence = range(step["cadence"] as? JsonObject)

        val meanPct = power?.let { 0.5 * (it.first.watts(athlete.ftpW) + it.second.watts(athlete.ftpW)) }
            ?.let { if (athlete.ftpW > 0) 100.0 * it / athlete.ftpW else null }
        val kind = when {
            step.bool("warmup") -> StepKind.WARMUP
            step.bool("cooldown") -> StepKind.COOLDOWN
            power == null -> StepKind.FREE
            ramp && power.first != power.second -> StepKind.RAMP
            meanPct != null -> kindForPercent(meanPct)
            else -> StepKind.STEADY
        }
        val text = step.string("text")?.trim()?.takeIf { it.isNotEmpty() } ?: hint?.cue
        val baseName = text?.lineSequence()?.first()?.take(32) ?: when (kind) {
            StepKind.WARMUP -> "Einfahren"
            StepKind.COOLDOWN -> "Ausfahren"
            StepKind.RAMP -> "Rampe"
            StepKind.FREE -> if (step.bool("maxeffort")) "Maximalbelastung" else "Freie Fahrt"
            StepKind.RECOVERY -> "Erholung"
            StepKind.WORK -> "Belastung"
            StepKind.STEADY -> "Grundlage"
        }
        out += WorkoutStep(
            name = baseName + suffix,
            durationS = duration,
            start = power?.first,
            end = power?.second,
            kind = kind,
            hrLowBpm = hr?.first,
            hrHighBpm = hr?.second,
            cadenceLow = cadence?.let { min(it.first, it.second).roundToInt() },
            cadenceHigh = cadence?.let { max(it.first, it.second).roundToInt() },
            text = text,
            section = section ?: hint?.section,
        )
    }

    /** Leistungsziel als (Anfang, Ende); ohne Rampe wird eine Spanne auf ihre Mitte gelegt. */
    private fun powerRange(step: JsonObject, athlete: AthleteProfile, ramp: Boolean): Pair<PowerSpec, PowerSpec>? {
        val spec = step["power"] as? JsonObject
        val resolved = range(step["_power"] as? JsonObject)
        val units = spec?.string("units")?.lowercase().orEmpty()
        val values = range(spec)

        val pair: Pair<PowerSpec, PowerSpec>? = when {
            values != null && units == "%ftp" ->
                PowerSpec.PercentFtp(values.first) to PowerSpec.PercentFtp(values.second)

            values != null && units == "w" -> PowerSpec.Watts(values.first) to PowerSpec.Watts(values.second)

            // Zonen und andere Bezüge (z. B. %mmp): die von Intervals.icu aufgelösten Watt verwenden
            resolved != null -> PowerSpec.Watts(resolved.first) to PowerSpec.Watts(resolved.second)

            values != null && units == "power_zone" -> {
                val low = zonePercent(athlete, min(values.first, values.second).roundToInt())
                val high = zonePercent(athlete, max(values.first, values.second).roundToInt())
                val mid = 0.5 * (low.first + high.second)
                PowerSpec.PercentFtp(mid) to PowerSpec.PercentFtp(mid)
            }

            else -> null
        }
        pair ?: return null
        if (ramp || pair.first == pair.second) return pair
        // Zielspanne ohne Rampe: ERG braucht einen Wert, also die Mitte.
        val mid: PowerSpec = when (val a = pair.first) {
            is PowerSpec.PercentFtp -> PowerSpec.PercentFtp(0.5 * (a.pct + (pair.second as PowerSpec.PercentFtp).pct))
            is PowerSpec.Watts -> PowerSpec.Watts(0.5 * (a.w + (pair.second as PowerSpec.Watts).w))
        }
        return mid to mid
    }

    /** Unter- und Obergrenze einer Leistungszone in % der FTP. */
    private fun zonePercent(athlete: AthleteProfile, zone: Int): Pair<Double, Double> {
        val bounds = athlete.powerZoneUpperPct.filter { it < 999 }
        val index = (zone - 1).coerceIn(0, bounds.size)
        val lower = if (index == 0) 0.0 else bounds[index - 1].toDouble()
        val upper = if (index < bounds.size) bounds[index].toDouble() else lower * 1.2
        return lower to upper
    }

    /** HF-Ziel in bpm als (unten, oben). */
    private fun hrRange(step: JsonObject, athlete: AthleteProfile): Pair<Int, Int>? {
        val resolved = range(step["_hr"] as? JsonObject)
        val spec = step["hr"] as? JsonObject
        val values = range(spec)
        val units = spec?.string("units")?.lowercase().orEmpty()
        val bpm: Pair<Double, Double>? = when {
            resolved != null -> resolved
            values == null -> null
            units == "bpm" -> values
            units == "%lthr" -> values.first / 100.0 * athlete.lthr to values.second / 100.0 * athlete.lthr
            units == "%hr" -> values.first / 100.0 * athlete.maxHr to values.second / 100.0 * athlete.maxHr
            units == "hr_zone" -> {
                val zones = athlete.hrZones.filter { it < 999 }
                val lowZone = (min(values.first, values.second).roundToInt() - 1).coerceIn(0, zones.size)
                val highZone = (max(values.first, values.second).roundToInt() - 1).coerceIn(0, zones.size)
                val lower = if (lowZone == 0) athlete.restingHr.toDouble() else zones[lowZone - 1].toDouble()
                val upper = if (highZone < zones.size) zones[highZone].toDouble() else athlete.maxHr.toDouble()
                lower to upper
            }
            else -> null
        }
        bpm ?: return null
        val low = min(bpm.first, bpm.second).roundToInt()
        val high = max(bpm.first, bpm.second).roundToInt()
        return if (high in 40..230) low to high else null
    }

    /** (start, end) einer Zielangabe; bei Einzelwert sind beide gleich. */
    private fun range(spec: JsonObject?): Pair<Double, Double>? {
        spec ?: return null
        spec.number("value")?.let { return it to it }
        val start = spec.number("start")
        val end = spec.number("end")
        if (start == null && end == null) return null
        return (start ?: end!!) to (end ?: start!!)
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content

    private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
}
