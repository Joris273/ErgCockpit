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

/** Ordnet einen Schritt nach seiner Intensität ein, wenn die Quelle nichts vorgibt. */
internal fun kindForPercent(pct: Double): StepKind = when {
    pct <= 55.0 -> StepKind.RECOVERY
    pct <= 90.0 -> StepKind.STEADY
    else -> StepKind.WORK
}

/** Liest Zwift-Workouts (`.zwo`). Leistungen stehen dort als Anteil der FTP. */
object ZwoParser {

    fun parse(xml: String, id: String, fallbackName: String = "Workout"): Workout {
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
        for (node in workoutNode.children()) {
            val duration = node.int("Duration")
            val cadence = node.intOrNull("Cadence")
            val cadLow = node.intOrNull("CadenceLow") ?: cadence
            val cadHigh = node.intOrNull("CadenceHigh") ?: cadence
            val text = node.children("textevent").firstOrNull()?.getAttribute("message")?.takeIf { it.isNotBlank() }
            when (node.tagName.lowercase()) {
                "warmup", "cooldown", "ramp" -> {
                    val low = node.pct("PowerLow") ?: node.pct("Power") ?: continue
                    val high = node.pct("PowerHigh") ?: low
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
                    val power = node.pct("Power") ?: node.pct("PowerLow") ?: continue
                    steps += WorkoutStep(nameFor(power), duration, PowerSpec.PercentFtp(power), kind = kindForPercent(power),
                        cadenceLow = cadLow, cadenceHigh = cadHigh, text = text)
                }

                "intervalst" -> {
                    val repeat = node.intOrNull("Repeat") ?: 1
                    val onDuration = node.int("OnDuration")
                    val offDuration = node.int("OffDuration")
                    val on = node.pct("OnPower") ?: node.pct("PowerOnHigh") ?: node.pct("PowerOnLow") ?: 100.0
                    val off = node.pct("OffPower") ?: node.pct("PowerOffHigh") ?: node.pct("PowerOffLow") ?: 50.0
                    for (i in 1..repeat) {
                        if (onDuration > 0) {
                            steps += WorkoutStep("Intervall $i/$repeat", onDuration, PowerSpec.PercentFtp(on), kind = StepKind.WORK,
                                cadenceLow = node.intOrNull("Cadence"), cadenceHigh = node.intOrNull("Cadence"))
                        }
                        if (offDuration > 0) {
                            steps += WorkoutStep("Erholung $i/$repeat", offDuration, PowerSpec.PercentFtp(off), kind = StepKind.RECOVERY,
                                cadenceLow = node.intOrNull("CadenceResting"), cadenceHigh = node.intOrNull("CadenceResting"))
                        }
                    }
                }

                "freeride", "maxeffort" -> {
                    val name = if (node.tagName.equals("maxeffort", ignoreCase = true)) "Maximalbelastung" else "Freie Fahrt"
                    steps += WorkoutStep(name, duration, start = null, kind = StepKind.FREE, text = text)
                }
            }
        }
        val valid = steps.filter { it.durationS > 0 }
        if (valid.isEmpty()) throw WorkoutParseException("ZWO-Datei enthält keine Abschnitte")
        return Workout(
            id = id,
            name = root.children("name").firstOrNull()?.textContent?.trim().orEmpty().ifBlank { fallbackName },
            description = root.children("description").firstOrNull()?.textContent?.trim().orEmpty(),
            steps = valid,
            source = WorkoutSource.FILE_ZWO,
        )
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
    private fun Element.int(name: String): Int = attr(name)?.replace(',', '.')?.toDoubleOrNull()?.roundToInt() ?: 0
    private fun Element.intOrNull(name: String): Int? = attr(name)?.replace(',', '.')?.toDoubleOrNull()?.roundToInt()

    /** Anteil der FTP → Prozent */
    private fun Element.pct(name: String): Double? = attr(name)?.replace(',', '.')?.toDoubleOrNull()?.let { it * 100.0 }
}

/**
 * Liest `.erg` (Watt) und `.mrc` (% der FTP). Beide Formate beschreiben das Profil als
 * Stützpunkte „Minute – Wert“; zwei Punkte zur selben Minute sind ein Sprung.
 */
object ErgMrcParser {

    fun parse(text: String, id: String, fallbackName: String = "Workout"): Workout {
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
                        val minute = parts[0].replace(',', '.').toDoubleOrNull()
                        val value = parts[1].replace(',', '.').toDoubleOrNull()
                        if (minute != null && value != null) points.add(minute to value)
                    }
                }
            }
        }
        if (points.size < 2) throw WorkoutParseException("Datei enthält keine Kursdaten")
        val percent = percentUnits ?: false

        val steps = ArrayList<WorkoutStep>()
        for (i in 1 until points.size) {
            val (t0, v0) = points[i - 1]
            val (t1, v1) = points[i]
            val duration = ((t1 - t0) * 60.0).roundToInt()
            if (duration <= 0) continue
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
        return Workout(
            id = id,
            name = fileName.substringBeforeLast('.').ifBlank { description.ifBlank { fallbackName } },
            description = description,
            steps = steps,
            source = if (percent) WorkoutSource.FILE_MRC else WorkoutSource.FILE_ERG,
        )
    }
}

/** Wählt den Parser nach der Dateiendung. */
object WorkoutFileImporter {
    fun parse(fileName: String, content: String): Workout {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val id = "file-" + base.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        val name = base.substringBeforeLast('.')
        return when (base.substringAfterLast('.', "").lowercase()) {
            "zwo" -> ZwoParser.parse(content, id, name)
            "erg", "mrc" -> ErgMrcParser.parse(content, id, name)
            else -> throw WorkoutParseException("Nicht unterstütztes Format: $base")
        }
    }
}
