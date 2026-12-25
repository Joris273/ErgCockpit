package de.ergcockpit.core.ftptest

import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.engine.RideSample
import de.ergcockpit.core.workout.FreeErg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Formeln, Zeitfenster und Gültigkeit beider FTP-Tests. */
class FtpTestResultTest {

    private val rpo = FtpTestProtocols.rpo(250)
    private val ramp = FtpTestProtocols.ramp(250)

    /**
     * Sekundenwerte einer Fahrt durch [workout]. [seconds] kürzt einzelne Schritte, [power] liefert die Leistung je
     * Schritt und Sekunde (`null` = Funkloch), [pauseMs] eine Pause vor dieser Sekunde.
     */
    private fun ride(
        workout: Workout,
        seconds: (Int) -> Int = { workout.steps[it].durationS },
        pauseMs: (step: Int, second: Int) -> Long = { _, _ -> 0L },
        power: (step: Int, second: Int) -> Int?,
    ): List<RideSample> {
        val out = ArrayList<RideSample>()
        var now = 1_797_000_000_000L
        for (step in workout.steps.indices) for (s in 0 until seconds(step)) {
            now += 1000 + pauseMs(step, s)
            out += RideSample(now, out.size + 1, power(step, s), null, 90, 10.0, 0.0, stepIndex = step)
        }
        return out
    }

    private fun Workout.phase(step: Int) = steps[step].testPhase

    /** RPO-Test mit festen Blockleistungen; davor und danach liegt die Leistung absichtlich weit daneben. */
    private fun rpoRide(p1: Int, p12: Int, seconds: (Int) -> Int = { rpo.steps[it].durationS }) =
        ride(rpo, seconds) { step, _ ->
            when (rpo.phase(step)) {
                TestPhase.SPRINT -> p1
                TestPhase.TRIAL -> p12
                TestPhase.RECOVERY -> 90
                else -> 900
            }
        }

    private fun rpoResult(samples: List<RideSample>) = FtpTestEvaluator.evaluate(rpo, samples) as RpoResult

    private fun rampResult(samples: List<RideSample>) = FtpTestEvaluator.evaluate(ramp, samples) as RampResult

    /** Stufe [number] (ab 1) der Rampe als Schrittindex */
    private fun stage(number: Int) = ramp.steps.indexOfFirst { it.testPhase == TestPhase.RAMP } + number - 1

    // ---- RPO 1–12 ----

    @Test
    fun `RPO - Referenzwerte aus dem Video, Formel und vollstaendige Fahrt`() {
        for ((p1, p12, deduction, ftp) in listOf(
            listOf(583.0, 335.0, 29.15, 306.0),
            listOf(530.0, 252.0, 26.50, 226.0),
            listOf(620.0, 305.0, 31.00, 274.0),
        )) {
            assertEquals(deduction, FtpFormulas.anaerobicDeductionW(p1), 1e-9)
            assertEquals(ftp.toInt(), FtpFormulas.rpoFtpW(p1, p12))

            val r = rpoResult(rpoRide(p1.toInt(), p12.toInt()))
            assertEquals(p1, r.p1W!!, 1e-9)
            assertEquals(p12, r.p12W!!, 1e-9)
            assertEquals(deduction, r.deductionW!!, 1e-9)
            assertEquals(100.0 * deduction / p12, r.deductionPctOfP12!!, 1e-9)
            assertEquals(ftp.toInt(), r.ftpW)
            assertTrue("${r.faults}", r.valid)
            assertEquals(emptyList<TestNote>(), r.notes)
        }
    }

    @Test
    fun `RPO - Mittelwerte zaehlen genau 60 und 720 Sekunden`() {
        val r = rpoResult(ride(rpo) { step, s ->
            when (rpo.phase(step)) {
                TestPhase.SPRINT -> 700 - 5 * s // Mittel 552,5
                TestPhase.TRIAL -> if (s < 360) 280 else 300
                else -> 0
            }
        })
        assertEquals(552.5, r.p1W!!, 1e-9)
        assertEquals(290.0, r.p12W!!, 1e-9)
        assertEquals(262, r.ftpW) // 290 − 27,625
    }

    @Test
    fun `RPO - kurze Funkloecher verfaelschen das Mittel nicht, gemeldete Nullen zaehlen, lange machen ungueltig`() {
        fun sprint(second: Int, lost: IntRange, value: Int?) = if (second in lost) value else 600
        fun result(lost: IntRange, value: Int?) = rpoResult(ride(rpo) { step, s ->
            when (rpo.phase(step)) {
                TestPhase.SPRINT -> sprint(s, lost, value)
                TestPhase.TRIAL -> 300
                else -> 100
            }
        })
        val dropout = result(20..25, null) // 6 s = 10 %
        assertEquals("fehlende Werte sind keine 0 W", 600.0, dropout.p1W!!, 1e-9)
        assertTrue(dropout.valid)
        assertEquals("gemeldete 0 W sind gemessen", 540.0, result(20..25, 0).p1W!!, 1e-9)

        val long = result(20..26, null)
        assertEquals(listOf(TestFault.MISSING_POWER), long.faults)
        assertFalse(long.valid)
    }

    @Test
    fun `RPO - abgebrochene Bloecke ergeben keine FTP zur Uebernahme`() {
        val sprint = rpo.steps.indexOfFirst { it.testPhase == TestPhase.SPRINT }
        val trial = rpo.steps.indexOfFirst { it.testPhase == TestPhase.TRIAL }
        fun shortened(step: Int, seconds: Int) = rpoResult(rpoRide(600, 300) { if (it == step) seconds else rpo.steps[it].durationS })

        val noSprint = shortened(sprint, 59)
        assertEquals(listOf(TestFault.SPRINT_INCOMPLETE), noSprint.faults)
        assertNull("ohne volle Minute auch keine Hochrechnung", noSprint.ftpW)

        val noTrial = shortened(trial, 719)
        assertEquals(listOf(TestFault.TRIAL_INCOMPLETE), noTrial.faults)
        assertFalse(noTrial.valid)
        assertEquals("Hochrechnung während der Fahrt", 270, noTrial.ftpW)

        val nothing = rpoResult(emptyList())
        assertEquals(listOf(TestFault.SPRINT_INCOMPLETE, TestFault.TRIAL_INCOMPLETE), nothing.faults)
        assertTrue(nothing.faults.all { it.incomplete })
        assertNull(nothing.p1W)
    }

    @Test
    fun `RPO - unplausible FTP und Pause im Block machen ungueltig`() {
        val negative = rpoResult(rpoRide(600, 20))
        assertEquals(-10, negative.ftpW)
        assertEquals(listOf(TestFault.IMPLAUSIBLE), negative.faults)

        fun paused(phase: TestPhase, ms: Long) = rpoResult(ride(rpo, pauseMs = { step, s -> if (rpo.phase(step) == phase && s == 30) ms else 0L }) { step, _ ->
            if (rpo.phase(step) == TestPhase.SPRINT) 600 else 300
        })
        assertEquals(listOf(TestFault.INTERRUPTED), paused(TestPhase.TRIAL, 5_001).faults)
        assertTrue(paused(TestPhase.TRIAL, 4_000).valid)
        assertTrue("eine Pause in der Erholung schadet nicht", paused(TestPhase.RECOVERY, 120_000).valid)

        // Zittern des Sekundentakts (hier je 0,4 s) ist keine Pause
        assertTrue(rpoResult(ride(rpo, pauseMs = { _, _ -> 400 }) { step, _ -> if (rpo.phase(step) == TestPhase.SPRINT) 600 else 300 }).valid)
    }

    @Test
    fun `RPO - verkuerzte Erholung und schwache Minute stehen als Hinweis am gueltigen Ergebnis`() {
        val recovery = rpo.steps.indexOfFirst { it.testPhase == TestPhase.RECOVERY }
        val short = rpoResult(rpoRide(600, 300) { if (it == recovery) 700 else rpo.steps[it].durationS })
        assertTrue(short.valid)
        assertEquals("der Vorlauf vor den zwölf Minuten zählt zur Erholung", 730, short.recoveryS)
        assertEquals(listOf(TestNote.SHORT_RECOVERY), short.notes)
        assertEquals(listOf(TestNote.WEAK_SPRINT), rpoResult(rpoRide(300, 300)).notes)
    }

    // ---- Stufentest ----

    @Test
    fun `Rampe - halbe letzte Stufe geht genau ins gleitende Fenster ein`() {
        // Stufe 14 = 360 W; danach 30 s in Stufe 15 = 380 W
        val r = rampResult(ride(ramp, { if (it <= stage(14)) ramp.steps[it].durationS else if (it == stage(15)) 30 else 0 }) { step, _ ->
            ramp.steps[step].start!!.watts(250).toInt()
        })
        assertEquals(370.0, r.bestMinuteW!!, 1e-9)
        assertEquals("0,75 · 370 = 277,5", 278, r.ftpW)
        assertEquals(15, r.stage)
        assertEquals(380, r.stageW)
        assertTrue(r.valid)
        assertEquals(listOf(TestNote.RAMP_BIAS), r.notes)
    }

    @Test
    fun `Rampe - unter 60 Sekunden ungueltig, ab 60 Sekunden gueltig, Einfahren zaehlt nie mit`() {
        fun result(seconds: Int) = rampResult(ride(ramp, { if (it < stage(1)) 300 else if (it == stage(1)) seconds else 0 }) { step, _ -> if (step < stage(1)) 500 else 200 })
        val short = result(59)
        assertEquals(listOf(TestFault.RAMP_TOO_SHORT), short.faults)
        assertNull(short.ftpW)
        assertFalse(short.valid)
        val enough = result(60)
        assertEquals(200.0, enough.bestMinuteW!!, 1e-9)
        assertEquals(150, enough.ftpW)
        assertTrue(enough.valid)
        assertNull(rampResult(emptyList()).stage)
    }

    @Test
    fun `Rampe - Auslaufen nach der Ausbelastung und Pause danach aendern nichts`() {
        val r = rampResult(ride(ramp, { if (it <= stage(6)) ramp.steps[it].durationS else 0 }, { step, s -> if (step == stage(6) && s == 40) 60_000 else 0 }) { step, s ->
            if (step == stage(6) && s >= 20) 0 else ramp.steps[step].start!!.watts(250).toInt()
        })
        // 40 s bei 180 W und 20 s bei 200 W
        assertEquals((40 * 180 + 20 * 200) / 60.0, r.bestMinuteW!!, 1e-9)
        assertEquals(6, r.stage)
        assertTrue("${r.faults}", r.valid)
    }

    @Test
    fun `Rampe - Pause vor der besten Minute und Funkloch an der Spitze machen ungueltig`() {
        val until = stage(8)
        fun result(pause: Long = 0, lost: (Int, Int) -> Boolean = { _, _ -> false }) = rampResult(
            ride(ramp, { if (it <= until) ramp.steps[it].durationS else 0 }, { step, s -> if (step == stage(4) && s == 10) pause else 0 }) { step, s ->
                if (lost(step, s)) null else ramp.steps[step].start!!.watts(250).toInt()
            },
        )
        assertTrue(result().valid)
        assertEquals("wer sich ausruht, fährt eine andere Rampe", listOf(TestFault.INTERRUPTED), result(pause = 30_000).faults)
        assertTrue(result(pause = 3_000).valid)
        assertTrue("wenige fehlende Sekunden schaden nicht", result { step, s -> step == until && s in 10..15 }.valid)
        assertEquals(
            "bleibt der Messwert an der Spitze weg, ist die beste Minute unbekannt",
            listOf(TestFault.MISSING_POWER), result { step, s -> step == until && s >= 10 }.faults,
        )
        assertEquals(listOf(TestFault.MISSING_POWER), result { _, _ -> true }.faults)
    }

    @Test
    fun `bestes gleitendes Mittel stimmt mit der einfachen Rechnung ueberein`() {
        val random = Random(4)
        val watts = List(900) { if (random.nextInt(40) == 0) null else 150 + it / 3 + random.nextInt(60) }
        val samples = watts.mapIndexed { i, w -> RideSample(1_000L * i, i + 1, w, null, null, 0.0, 0.0) }
        val expected = (0..watts.size - 60).mapNotNull { from ->
            val window = watts.subList(from, from + 60)
            window.filterNotNull().takeIf { it.size >= 54 }?.average()
        }.max()
        val best = FtpTestEvaluator.bestMinute(samples)
        assertNotNull(best)
        assertEquals(expected, best!!.meanW, 1e-9)
    }

    @Test
    fun `andere Einheiten haben kein Testergebnis`() {
        assertNull(FtpTestEvaluator.evaluate(FreeErg.workout(150), emptyList()))
    }
}
