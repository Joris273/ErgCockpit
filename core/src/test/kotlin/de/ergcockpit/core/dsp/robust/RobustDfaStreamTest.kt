package de.ergcockpit.core.dsp.robust

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Der Live-Strom muss am Ende genau die Fenster der Gesamtauswertung liefern, und ein einmal final
 * gemeldetes Fenster darf sich nie mehr ändern (die Liste wächst nur an).
 */
class RobustDfaStreamTest {

    private val liveReport = ArrayList<String>()

    /** Spielt [rr] paketweise ein (1–3 Schläge, Aktualisierung je Paket) und vergleicht mit der Gesamtauswertung. */
    private fun check(name: String, rrRaw: DoubleArray, seed: Int = 1) {
        val rr = rrRaw.filter(RobustDfa::isUsable).map(RobustDfa::quantize).toDoubleArray()
        val batch = RobustDfa.analyse(rr).windows
        val stream = RobustDfaStream(initialCapacity = 64)
        val rnd = Random(seed)
        var wallMs = 0L
        var i = 0
        var finalsBeforeEnd = 0
        val live = HashMap<Double, Double?>()
        while (i < rr.size) {
            val k = minOf(rr.size - i, 1 + rnd.nextInt(3))
            repeat(k) {
                wallMs += rr[i].toLong()
                stream.add(rr[i], wallMs)
                i++
            }
            val newly = stream.update()
            finalsBeforeEnd += newly.size
            // alles bisher final Gemeldete stimmt schon mit der Gesamtauswertung überein
            for (w in newly) {
                val idx = stream.finals.indexOf(w)
                assertEquals("$name: frühes Fenster ${w.window.tEndS}", batch[idx], w.window)
            }
            stream.provisional?.let { live[it.window.tEndS] = it.window.exportedAlpha1 }
        }
        stream.finish()
        // Live gegen final (Befund K1): Die vorläufigen Fenster schließen erkannte Einbrüche schon aus
        val compared = stream.finals.mapNotNull { f -> live[f.window.tEndS]?.let { l -> f.window.exportedAlpha1?.let { l - it } } }
        val off = compared.count { kotlin.math.abs(it) > LIVE_TOLERANCE }
        liveReport += "$name: ${compared.size} verglichen, $off über $LIVE_TOLERANCE"
        println("Live gegen final – ${liveReport.last()}")
        assertTrue("$name: live weicht ab ($off von ${compared.size})", off <= compared.size * LIVE_MAX_OFF_FRACTION)
        // Markierungen fürs Diagramm gleichen der Gesamtauswertung
        val all = RobustDfa.analyse(rr)
        var w = 0L
        val wall = LongArray(rr.size) { w += rr[it].toLong(); w }
        assertEquals("$name: Markierungen", AlphaMarks.of(all.artifacts, all.transients, wall, rr), stream.marks())
        assertEquals("$name: Fensterzahl", batch.size, stream.finals.size)
        for (k in batch.indices) assertEquals("$name: Fenster ${batch[k].tEndS}", batch[k], stream.finals[k].window)
        assertTrue("$name: Strom schließt schon während der Fahrt ab ($finalsBeforeEnd/${batch.size})", finalsBeforeEnd >= batch.size - 60)
        assertTrue(stream.pending.isEmpty())
    }

    @Test
    fun synthetischeReihenGleichDerGesamtauswertung() {
        val text = javaClass.getResource("/robustdfa/synthetisch_referenz.json")!!.readText()
        for ((name, ref) in Json.parseToJsonElement(text).jsonObject) {
            check(name, ref.jsonObject["rr"]!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray())
        }
    }

    @Test
    fun unbrauchbareIntervalleWerdenVerworfen() {
        val s = RobustDfaStream()
        assertEquals(false, s.add(Double.NaN, 0))
        assertEquals(false, s.add(0.0, 0))
        assertEquals(false, s.add(70_000.0, 0))
        assertEquals(true, s.add(612.4, 0))
        assertEquals(1, s.size)
    }

    @Test
    fun langeFahrtSchnellGenug() {
        val rr = longRide(15_000, Random(7))
        val t0 = System.nanoTime()
        val batch = RobustDfa.analyse(rr.map(RobustDfa::quantize).toDoubleArray())
        val batchMs = (System.nanoTime() - t0) / 1e6

        val stream = RobustDfaStream()
        var wallMs = 0L
        var nextUpdate = 1000L
        var maxUpdateMs = 0.0
        val t1 = System.nanoTime()
        for (v in rr) {
            wallMs += v.toLong()
            stream.add(v, wallMs)
            if (wallMs >= nextUpdate) {
                val u0 = System.nanoTime()
                stream.update()
                maxUpdateMs = maxOf(maxUpdateMs, (System.nanoTime() - u0) / 1e6)
                nextUpdate += 1000L
            }
        }
        stream.finish()
        val streamMs = (System.nanoTime() - t1) / 1e6
        println("15000 Schläge: Gesamtauswertung %.0f ms, Strom gesamt %.0f ms, längste Sekunde %.1f ms".format(batchMs, streamMs, maxUpdateMs))
        assertEquals(batch.windows, stream.finals.map { it.window })
        assertTrue("Gesamtauswertung $batchMs ms", batchMs < 5_000)
        assertTrue("längste Aktualisierung $maxUpdateMs ms", maxUpdateMs < 200)
    }

    @Test
    fun beispielfahrtGleichDerGesamtauswertung() {
        val dir = System.getProperty("ergcockpit.referenz")
            ?: System.getenv("LOCALAPPDATA")?.let { "$it\\ErgCockpit\\referenz" }
        val file = dir?.let { File(it, "data/beispiel_referenz.json") }
        assumeTrue("Beispielfahrt liegt nur lokal", file != null && file.exists())
        val rr = Json.parseToJsonElement(file!!.readText()).jsonObject["rr"]!!.jsonArray.map { it.jsonPrimitive.double }
        check("Beispielfahrt", rr.toDoubleArray(), seed = 3)
    }

    companion object {
        /** so weit darf ein Live-Wert vom finalen Wert desselben Fensters abweichen … */
        const val LIVE_TOLERANCE = 0.1

        /** … bei höchstens diesem Anteil der Fenster (vorher bis 27 % mit bis zu 0,8 Abweichung) */
        const val LIVE_MAX_OFF_FRACTION = 0.05

        /** Synthetische lange Fahrt: AR(1)-Rauschen, Atmung, langsame Drift, Extraschläge und HF-Einbrüche. */
        fun longRide(n: Int, rnd: Random): DoubleArray {
            val out = DoubleArray(n)
            var ar = 0.0
            var i = 0
            while (i < n) {
                ar = 0.7 * ar + rnd.nextDouble(-20.0, 20.0)
                val base = 620.0 + 40.0 * sin(2 * PI * i / 3000.0)
                val resp = 8.0 * sin(2 * PI * i / 3.2)
                val dip = if (i % 1700 in 0..25) -60.0 * sin(PI * (i % 1700) / 25.0) else 0.0
                out[i] = base + ar + resp + dip
                if (i % 997 == 500 && i + 1 < n) {
                    out[i] *= 0.6
                    out[i + 1] = out[i] / 0.6 * 1.4
                    i++
                }
                i++
            }
            return out
        }
    }
}
