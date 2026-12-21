package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt

class WorkoutParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Grenzen für importierte Workouts (Befund M10). Werte darüber sind Tipp- oder Formatfehler (etwa Watt statt
 * FTP-Anteil in einer ZWO-Datei) und führen zur Ablehnung der Datei mit einer verständlichen Meldung.
 */
object ImportLimits {
    /** längster einzelner Abschnitt */
    const val MAX_STEP_S = 6 * 3600

    /** längstes Workout */
    const val MAX_TOTAL_S = 12 * 3600

    /** meiste Wiederholungen eines Intervallblocks */
    const val MAX_REPEAT = 100

    /** meiste Abschnitte nach dem Ausrollen der Wiederholungen */
    const val MAX_STEPS = 2000

    /** höchste Leistung in Prozent der FTP */
    const val MAX_PERCENT_FTP = 500.0

    /** höchste Leistung in Watt */
    const val MAX_WATTS = 2000.0

    /** Prüft alle Abschnitte; wirft [WorkoutParseException] mit Angabe des Abschnitts. */
    fun check(workout: Workout): Workout {
        if (workout.steps.size > MAX_STEPS) {
            throw WorkoutParseException("Zu viele Abschnitte (${workout.steps.size}, höchstens $MAX_STEPS)")
        }
        var total = 0L
        workout.steps.forEachIndexed { i, s ->
            val where = "Abschnitt ${i + 1} („${s.name}“)"
            if (!s.openEnded && s.durationS !in 1..MAX_STEP_S) {
                throw WorkoutParseException("$where: Dauer ${s.durationS} s liegt außerhalb von 1 s bis ${MAX_STEP_S / 3600} h")
            }
            for (p in listOfNotNull(s.start, s.end)) checkPower(p, where)
            total += s.durationS
        }
        if (total > MAX_TOTAL_S) throw WorkoutParseException("Workout dauert länger als ${MAX_TOTAL_S / 3600} h")
        return workout
    }

    private fun checkPower(p: PowerSpec, where: String) {
        val (value, max, unit) = when (p) {
            is PowerSpec.Watts -> Triple(p.w, MAX_WATTS, "W")
            is PowerSpec.PercentFtp -> Triple(p.pct, MAX_PERCENT_FTP, "% FTP")
        }
        if (!value.isFinite() || value < 0.0 || value > max) {
            throw WorkoutParseException("$where: Leistung $value $unit liegt außerhalb von 0 bis ${max.toInt()} $unit")
        }
    }
}

/** Liest eine Zahl; `null` bei leerem Text, Ausnahme bei unlesbarem, nicht endlichem oder negativem Wert. */
private fun number(text: String?, what: String): Double? {
    val raw = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val value = raw.replace(',', '.').toDoubleOrNull()
    if (value == null || !value.isFinite() || value < 0.0) throw WorkoutParseException("$what: „$raw“ ist kein gültiger Wert")
    return value
}

/** Ordnet einen Schritt nach seiner Intensität ein, wenn die Quelle nichts vorgibt. */
internal fun kindForPercent(pct: Double): StepKind = when {
    pct <= 55.0 -> StepKind.RECOVERY
    pct <= 90.0 -> StepKind.STEADY
    else -> StepKind.WORK
}

/** Liest Zwift-Workouts (`.zwo`). Leistungen stehen dort als Anteil der FTP. */
object ZwoParser {

    /**
     * @param skipped erhält eine Beschreibung jedes übersprungenen Abschnitts (Dauer 0, unbekannter Typ)
     */
    fun parse(xml: String, id: String, fallbackName: String = "Workout", skipped: MutableList<String>? = null): Workout {
        val root = try {
            val factory = DocumentBuilderFactory.newInstance()
            // Externe Entitäten sind in Workout-Dateien nie nötig und werden abgeschaltet.
            for (feature in listOf(
                "http://apache.org/xml/features/disallow-doctype-decl",
            )) {
                try {
                    factory.setFeature(feature, true)
                } catch (_: Exception) {
                    // Nicht jeder Parser kennt den Schalter; dann greifen die Einstellungen darunter.
                }
            }
            factory.isExpandEntityReferences = false
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml.trimStart('﻿')))).documentElement
        } catch (e: Exception) {
            throw WorkoutParseException("ZWO-Datei ist kein gültiges XML: ${e.message}", e)
        }
        val workoutNode = root.children("workout").firstOrNull()
            ?: throw WorkoutParseException("ZWO-Datei ohne <workout>-Abschnitt")

        val steps = ArrayList<WorkoutStep>()
        for ((index, node) in workoutNode.children().withIndex()) {
            val where = "Abschnitt ${index + 1} (<${node.tagName}>)"
            val duration = node.int("Duration", where)
            val cadence = node.intOrNull("Cadence")
            val cadLow = node.intOrNull("CadenceLow") ?: cadence
            val cadHigh = node.intOrNull("CadenceHigh") ?: cadence
            val text = node.children("textevent").firstOrNull()?.getAttribute("message")?.takeIf { it.isNotBlank() }
            when (node.tagName.lowercase()) {
                "warmup", "cooldown", "ramp" -> {
                    val low = node.pct("PowerLow", where) ?: node.pct("Power", where)
                        ?: throw WorkoutParseException("$where: keine Leistung angegeben")
                    val high = node.pct("PowerHigh", where) ?: low
                    val kind = when (node.tagName.lowercase()) {
                        "warmup" -> StepKind.WARMUP
                        "cooldown" -> StepKind.COOLDOWN
                        else -> StepKind.RAMP
                    }
                    val name = when (kind) {
                        StepKind.WARMUP -> "Einfahren"
                        StepKind.COOLDOWN -> "Ausfahren"
                        else -> "Rampe"
                    }
                    steps += WorkoutStep(name, duration, PowerSpec.PercentFtp(low), PowerSpec.PercentFtp(high), kind,
                        cadenceLow = cadLow, cadenceHigh = cadHigh, text = text)
                }

                "steadystate" -> {
                    val power = node.pct("Power", where) ?: node.pct("PowerLow", where)
                        ?: throw WorkoutParseException("$where: keine Leistung angegeben")
                    steps += WorkoutStep(nameFor(power), duration, PowerSpec.PercentFtp(power), kind = kindForPercent(power),
                        cadenceLow = cadLow, cadenceHigh = cadHigh, text = text)
                }

                "intervalst" -> {
                    val repeat = node.intOrNull("Repeat", where) ?: 1
                    if (repeat !in 1..ImportLimits.MAX_REPEAT) {
                        throw WorkoutParseException("$where: $repeat Wiederholungen (erlaubt 1 bis ${ImportLimits.MAX_REPEAT})")
                    }
                    val onDuration = node.int("OnDuration", where)
                    val offDuration = node.int("OffDuration", where)
                    if (onDuration <= 0 && offDuration <= 0) {
                        skipped?.add("$where: ohne Dauer")
                        continue
                    }
                    // OnPower gilt konstant; PowerOnLow/PowerOnHigh beschreiben eine Rampe von Low nach High (Befund M5)
                    val onFixed = node.pct("OnPower", where)
                    val onStart = onFixed ?: node.pct("PowerOnLow", where) ?: node.pct("PowerOnHigh", where) ?: 100.0
                    val onEnd = onFixed ?: node.pct("PowerOnHigh", where) ?: onStart
                    val offFixed = node.pct("OffPower", where)
                    val offStart = offFixed ?: node.pct("PowerOffLow", where) ?: node.pct("PowerOffHigh", where) ?: 50.0
                    val offEnd = offFixed ?: node.pct("PowerOffHigh", where) ?: offStart
                    for (i in 1..repeat) {
                        if (onDuration > 0) {
                            steps += WorkoutStep("Intervall $i/$repeat", onDuration, PowerSpec.PercentFtp(onStart),
                                end = PowerSpec.PercentFtp(onEnd), kind = StepKind.WORK,
                                cadenceLow = cadence, cadenceHigh = cadence)
                        }
                        if (offDuration > 0) {
                            steps += WorkoutStep("Erholung $i/$repeat", offDuration, PowerSpec.PercentFtp(offStart),
                                end = PowerSpec.PercentFtp(offEnd), kind = StepKind.RECOVERY,
                                cadenceLow = node.intOrNull("CadenceResting", where), cadenceHigh = node.intOrNull("CadenceResting", where))
                        }
                    }
                }

                "freeride", "maxeffort" -> {
                    val name = if (node.tagName.equals("maxeffort", ignoreCase = true)) "Maximalbelastung" else "Freie Fahrt"
                    steps += WorkoutStep(name, duration, start = null, kind = StepKind.FREE, text = text)
                }

                "textevent" -> Unit // Texte außerhalb eines Abschnitts haben keine Dauer
                else -> skipped?.add("$where: unbekannter Abschnittstyp")
            }
            if (steps.size > ImportLimits.MAX_STEPS) throw WorkoutParseException("Zu viele Abschnitte (höchstens ${ImportLimits.MAX_STEPS})")
        }
        val valid = steps.filter { it.durationS > 0 }
        if (valid.size < steps.size) skipped?.add("${steps.size - valid.size} Abschnitte ohne Dauer")
        if (valid.isEmpty()) throw WorkoutParseException("ZWO-Datei enthält keine Abschnitte")
        return ImportLimits.check(Workout(
            id = id,
            name = root.children("name").firstOrNull()?.textContent?.trim().orEmpty().ifBlank { fallbackName },
            description = root.children("description").firstOrNull()?.textContent?.trim().orEmpty(),
            steps = valid,
            source = WorkoutSource.FILE_ZWO,
        ))
    }

    private fun nameFor(pct: Double): String = when (kindForPercent(pct)) {
        StepKind.RECOVERY -> "Erholung"
        StepKind.WORK -> "Belastung"
        else -> "Grundlage"
    }

    private fun Element.children(tag: String? = null): List<Element> {
        val out = ArrayList<Element>()
        val nodes = childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && (tag == null || n.tagName.equals(tag, ignoreCase = true))) out.add(n)
        }
        return out
    }

    private fun Element.attr(name: String): String? = getAttribute(name).takeIf { it.isNotBlank() }
    private fun Element.int(name: String, where: String): Int = intOrNull(name, where) ?: 0

    private fun Element.intOrNull(name: String, where: String = tagName): Int? {
        val value = number(attr(name), "$where $name") ?: return null
        if (value > Int.MAX_VALUE) throw WorkoutParseException("$where $name: Wert $value ist zu groß")
        return value.roundToInt()
    }

    /**
     * Anteil der FTP → Prozent. Werte ab 10 (= 1000 %) sind fast sicher Watt statt Anteil und werden mit
     * Hinweis abgelehnt (die Obergrenze selbst prüft [ImportLimits]).
     */
    private fun Element.pct(name: String, where: String): Double? {
        val fraction = number(attr(name), "$where $name") ?: return null
        if (fraction >= 10.0) {
            throw WorkoutParseException("$where $name: $fraction sieht nach Watt aus – ZWO erwartet den Anteil der FTP (z. B. 0.85)")
        }
        return fraction * 100.0
    }
}

/**
 * Liest `.erg` (Watt) und `.mrc` (% der FTP). Beide Formate beschreiben das Profil als
 * Stützpunkte „Minute – Wert“; zwei Punkte zur selben Minute sind ein Sprung.
 */
object ErgMrcParser {

    /** @param defaultPercent Einheit, wenn die Datei keine MINUTES-Zeile hat: `.mrc` ist % FTP, `.erg` Watt (Befund M5) */
    fun parse(
        text: String, id: String, fallbackName: String = "Workout", skipped: MutableList<String>? = null,
        defaultPercent: Boolean = false,
    ): Workout {
        val lines = text.trimStart('﻿').lines().map { it.trim() }
        var inHeader = false
        var inData = false
        var description = ""
        var fileName = ""
        var percentUnits: Boolean? = null
        val points = ArrayList<Pair<Double, Double>>()

        for (line in lines) {
            if (line.isEmpty()) continue
            val upper = line.uppercase()
            when {
                upper == "[COURSE HEADER]" -> inHeader = true
                upper == "[END COURSE HEADER]" -> inHeader = false
                upper == "[COURSE DATA]" -> inData = true
                upper == "[END COURSE DATA]" -> inData = false
                inHeader -> {
                    val key = line.substringBefore('=').trim().uppercase()
                    val value = line.substringAfter('=', "").trim()
                    when {
                        key == "DESCRIPTION" -> description = value
                        key == "FILE NAME" -> fileName = value
                        !line.contains('=') && upper.startsWith("MINUTES") -> {
                            percentUnits = upper.contains("PERCENT")
                        }
                    }
                }
                inData -> {
                    val parts = line.split(Regex("[\\s;]+")).filter { it.isNotEmpty() }
                    if (parts.size >= 2) {
                        val where = "Kurszeile ${points.size + 1}"
                        val minute = number(parts[0], "$where Minute")!!
                        val value = number(parts[1], "$where Wert")!!
                        if (points.isNotEmpty() && minute < points.last().first) {
                            throw WorkoutParseException("$where: Minute ${parts[0]} liegt vor der vorigen – Kursdaten müssen aufsteigend sortiert sein")
                        }
                        points.add(minute to value)
                    } else {
                        skipped?.add("unlesbare Kurszeile „$line“")
                    }
                }
            }
        }
        if (points.size < 2) throw WorkoutParseException("Datei enthält keine Kursdaten")
        val percent = percentUnits ?: defaultPercent

        val steps = ArrayList<WorkoutStep>()
        for (i in 1 until points.size) {
            val (t0, v0) = points[i - 1]
            val (t1, v1) = points[i]
            val seconds = (t1 - t0) * 60.0
            if (seconds > ImportLimits.MAX_STEP_S) {
                throw WorkoutParseException("Abschnitt ab Minute $t0 dauert länger als ${ImportLimits.MAX_STEP_S / 3600} h")
            }
            val duration = seconds.roundToInt()
            if (duration <= 0) continue // zwei Punkte zur selben Minute: Sprung, kein Abschnitt
            val start: PowerSpec = if (percent) PowerSpec.PercentFtp(v0) else PowerSpec.Watts(v0)
            val end: PowerSpec = if (percent) PowerSpec.PercentFtp(v1) else PowerSpec.Watts(v1)
            val ramp = v0 != v1
            steps += WorkoutStep(
                name = if (ramp) "Rampe" else "Abschnitt ${steps.size + 1}",
                durationS = duration,
                start = start,
                end = end,
                kind = if (ramp) StepKind.RAMP else if (percent) kindForPercent(v0) else StepKind.STEADY,
            )
        }
        if (steps.isEmpty()) throw WorkoutParseException("Datei enthält keine Abschnitte")
        return ImportLimits.check(Workout(
            id = id,
            name = fileName.substringBeforeLast('.').ifBlank { description.ifBlank { fallbackName } },
            description = description,
            steps = steps,
            source = if (percent) WorkoutSource.FILE_MRC else WorkoutSource.FILE_ERG,
        ))
    }
}

/** Wählt den Parser nach der Dateiendung. */
object WorkoutFileImporter {
    /** @param skipped erhält eine Beschreibung jedes übersprungenen Abschnitts, damit der Import ihn melden kann */
    fun parse(fileName: String, content: String, skipped: MutableList<String>? = null): Workout {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val id = "file-" + base.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        val name = base.substringBeforeLast('.')
        val ext = base.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "zwo" -> ZwoParser.parse(content, id, name, skipped)
            "erg", "mrc" -> ErgMrcParser.parse(content, id, name, skipped, defaultPercent = ext == "mrc")
            else -> throw WorkoutParseException("Nicht unterstütztes Format: $base")
        }
    }
}
