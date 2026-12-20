package de.ergcockpit.core.dsp.robust

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Der Kotlin-Port muss Fenster für Fenster dasselbe liefern wie der Prototyp `robust_dfa.py`.
 *
 * Synthetische Reihen (ohne echte Messdaten) liegen als Referenz im Repo. Die echte Beispielfahrt liegt nur
 * lokal unter `%LOCALAPPDATA%\ErgCockpit\referenz\data` (oder `-Dergcockpit.referenz=<Ordner>`); fehlt sie,
 * wird der Test übersprungen.
 */
class RobustDfaReferenceTest {

    private fun reasonCodes(reasons: List<QualityReason>) = reasons.map {
        when (it) {
            // Der Prototyp unterscheidet die beiden Fälle nicht (Befund M5: nur der Grundtext der App ist genauer)
            QualityReason.TooManyExcluded, QualityReason.TooFewBeats -> "zu viele Artefakte/ausgeschlossene Schläge"
            QualityReason.ArtifactsElevated -> "Artefaktanteil erhöht"
            is QualityReason.RhythmDominates -> "Atemrhythmus dominiert (~${it.roundedBeats} Schläge/Zyklus)"
            QualityReason.NonlinearFit -> "log-log-Verlauf nicht linear"
            QualityReason.TransientExcluded -> "Einbruch ausgeschlossen"
        }
    }

    private fun qualityText(q: Alpha1Quality) = q.label

    private fun JsonElement.doubleOrNull(): Double? = if (this is JsonNull) null else jsonPrimitive.double

    /** Vergleicht eine Auswertung mit der Referenz; gibt die Zahl der Fenster zurück. */
    private fun compare(name: String, ref: JsonObject): Int {
        val rr = ref["rr"]!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
        val res = RobustDfa.analyse(rr)
        val expArt = ref["artifacts"]!!.jsonArray.map { it.jsonPrimitive.int }
        val expTrans = ref["transients"]!!.jsonArray.map { it.jsonPrimitive.int }
        assertEquals("$name: Artefakte", expArt, res.artifacts.indices.filter { res.artifacts[it] })
        assertEquals("$name: Einbrüche", expTrans, res.transients.indices.filter { res.transients[it] })
        val expWindows = ref["windows"]!!.jsonArray
        assertEquals("$name: Fensterzahl", expWindows.size, res.windows.size)
        for ((i, e) in expWindows.withIndex()) {
            val w = res.windows[i]
            val o = e.jsonObject
            val at = "$name, Fenster ${o["t_end"]}"
            assertEquals(at, o["t_end"]!!.jsonPrimitive.double, w.tEndS, 1e-9)
            val a1 = o["a1"]!!.doubleOrNull()
            if (a1 == null) assertEquals(at, null, w.alpha1) else assertEquals(at, a1, w.alpha1!!, 1e-9)
            assertEquals(at, o["quality"]!!.jsonPrimitive.content, qualityText(w.quality))
            assertEquals(at, o["artifact_pct"]!!.jsonPrimitive.double, w.artifactPct, 1e-9)
            assertEquals(at, o["excluded_pct"]!!.jsonPrimitive.double, w.excludedPct, 1e-9)
            o["r2"]!!.doubleOrNull()?.let { assertEquals(at, it, w.r2, 1e-9) }
            o["rhythm_beats"]!!.doubleOrNull()?.let { assertEquals(at, it, w.rhythm!!.beatsPerCycle, 1e-9) }
            o["rhythm_dominance"]!!.doubleOrNull()?.let { assertEquals(at, it, w.rhythm!!.dominance, 1e-9) }
            assertEquals(at, o["reasons"]!!.jsonArray.map { it.jsonPrimitive.content }, reasonCodes(w.reasons))
        }
        return res.windows.size
    }

    @Test
    fun synthetischeReihenGleichDemPrototyp() {
        val text = javaClass.getResource("/robustdfa/synthetisch_referenz.json")!!.readText()
        val all = Json.parseToJsonElement(text).jsonObject
        assertEquals(setOf("atmung", "extraschlaege", "einbruch", "rauschen"), all.keys)
        for ((name, ref) in all) assertTrue(compare(name, ref.jsonObject) > 100)
    }

    @Test
    fun beispielfahrtGleichDemPrototyp() {
        val dir = System.getProperty("ergcockpit.referenz")
            ?: System.getenv("LOCALAPPDATA")?.let { "$it\\ErgCockpit\\referenz" }
        val file = dir?.let { File(it, "data/beispiel_referenz.json") }
        assumeTrue("Beispielfahrt liegt nur lokal", file != null && file.exists())
        compare("Beispielfahrt", Json.parseToJsonElement(file!!.readText()).jsonObject)
    }
}
