package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WorkoutPlayerTest {

    private fun workout() = Workout(
        id = "t", name = "Test", source = WorkoutSource.FILE_ZWO,
        steps = listOf(
            WorkoutStep("Einfahren", 60, PowerSpec.PercentFtp(50.0), PowerSpec.PercentFtp(70.0), StepKind.WARMUP),
            WorkoutStep("Belastung", 120, PowerSpec.PercentFtp(100.0), kind = StepKind.WORK),
            WorkoutStep("Erholung", 60, PowerSpec.Watts(100.0), kind = StepKind.RECOVERY),
        ),
    )

    @Test
    fun `laeuft Schritte ab, meldet Countdown und Ende`() {
        val p = WorkoutPlayer(workout(), ftpW = 200)
        assertEquals(PlayerStatus.READY, p.status)
        assertTrue(p.tick().isEmpty())
        assertEquals(listOf(PlayerEvent.StepStarted(0, false)), p.start())
        assertEquals(100.0, p.snapshot().baseTargetW!!, 1e-9)

        val events = ArrayList<PlayerEvent>()
        repeat(54) { events += p.tick() }
        assertTrue(events.isEmpty())
        repeat(5) { events += p.tick() }
        assertEquals((5 downTo 1).map { PlayerEvent.Countdown(it) }, events)
        assertEquals(listOf(PlayerEvent.StepStarted(1, false)), p.tick())
        assertEquals(60, p.totalElapsedS)
        assertEquals(200.0, p.snapshot().baseTargetW!!, 1e-9)

        events.clear()
        repeat(180) { events += p.tick() }
        assertEquals(PlayerEvent.Finished, events.last())
        assertEquals(PlayerStatus.FINISHED, p.status)
        // Auch das Ende des letzten Schritts wird heruntergezählt: hier der Wechsel zur Erholung und das Workout-Ende.
        assertEquals(10, events.count { it is PlayerEvent.Countdown })
        assertEquals((5 downTo 1).map { PlayerEvent.Countdown(it) }, events.dropLast(1).takeLast(5))
        assertEquals(240, p.totalElapsedS)
        assertTrue(p.tick().isEmpty())
    }

    @Test
    fun `Rampe steigt linear, Zeiten stimmen`() {
        val p = WorkoutPlayer(workout(), ftpW = 200)
        p.start()
        repeat(30) { p.tick() }
        val s = p.snapshot()
        // 50 → 70 % von 200 W über 60 s: erste Sekunde 100 W, letzte 140 W (Befund N2), also 40 W auf 59 Schritte
        assertEquals(100.0 + 40.0 * 30 / 59, s.planTargetW!!, 1e-9)
        assertEquals(30, s.elapsedInStepS)
        assertEquals(30, s.remainingInStepS)
        assertEquals(30, s.totalElapsedS)
        assertEquals(210, s.totalRemainingS)
        assertEquals("Belastung", s.nextStep!!.name)
        assertEquals(200.0, s.nextTargetW!!, 1e-9)
    }

    @Test
    fun `Rampe beginnt beim Anfangs- und endet beim Endwert (Befund N2)`() {
        val p = WorkoutPlayer(workout(), ftpW = 200)
        p.start()
        val values = ArrayList<Double>()
        repeat(60) {
            values += p.snapshot().planTargetW!!
            p.tick()
        }
        assertEquals(100.0, values.first(), 1e-9)
        assertEquals(140.0, values.last(), 1e-9)
        assertEquals(120.0, values.average(), 1e-9)
    }

    @Test
    fun `Schritte ohne Dauer werden ohne Zeitverlust uebersprungen (Befund N2)`() {
        val w = Workout(
            id = "n", name = "Null", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("leer", 0, PowerSpec.Watts(50.0)),
                WorkoutStep("A", 10, PowerSpec.Watts(100.0)),
                WorkoutStep("negativ", -5, PowerSpec.Watts(300.0)),
                WorkoutStep("B", 10, PowerSpec.Watts(150.0)),
                WorkoutStep("leer am Ende", 0, PowerSpec.Watts(50.0)),
            ),
        )
        val p = WorkoutPlayer(w, 200)
        assertEquals(listOf(PlayerEvent.StepStarted(1, false)), p.start())
        assertEquals(20, p.snapshot().totalRemainingS)
        assertEquals("B", p.snapshot().nextStep!!.name)
        assertEquals(150.0, p.snapshot().nextTargetW!!, 1e-9)
        val events = ArrayList<PlayerEvent>()
        repeat(10) { events += p.tick() }
        assertEquals(PlayerEvent.StepStarted(3, false), events.last())
        repeat(10) { events += p.tick() }
        assertEquals(PlayerEvent.Finished, events.last())
        assertEquals(20, p.totalElapsedS)

        val leer = WorkoutPlayer(w.copy(steps = listOf(w.steps[0], w.steps[2])), 200)
        assertEquals(listOf(PlayerEvent.Finished), leer.start())
    }

    @Test
    fun `Pause haelt die Workout-Zeit an`() {
        val p = WorkoutPlayer(workout(), 200)
        p.start()
        repeat(10) { p.tick() }
        p.pause()
        repeat(100) { assertTrue(p.tick().isEmpty()) }
        assertEquals(10, p.totalElapsedS)
        p.resume()
        p.tick()
        assertEquals(11, p.totalElapsedS)
    }

    @Test
    fun `Vor- und Zurueckspringen`() {
        val p = WorkoutPlayer(workout(), 200)
        p.start()
        repeat(20) { p.tick() }
        assertEquals(listOf(PlayerEvent.StepStarted(1, true)), p.skipForward())
        assertEquals(0, p.elapsedInStepS)
        repeat(30) { p.tick() }
        // nach mehr als 5 s: laufenden Schritt neu starten
        assertEquals(listOf(PlayerEvent.StepStarted(1, true)), p.skipBack())
        assertEquals(1, p.stepIndex)
        // direkt danach: einen Schritt zurück
        assertEquals(listOf(PlayerEvent.StepStarted(0, true)), p.skipBack())
        assertEquals(0, p.stepIndex)
        assertEquals(50, p.totalElapsedS)

        p.jumpTo(2)
        assertEquals(2, p.stepIndex)
        assertEquals(listOf(PlayerEvent.Finished), p.skipForward())
        assertEquals(PlayerStatus.FINISHED, p.status)
    }

    @Test
    fun `Schritt verlaengern und verkuerzen`() {
        val p = WorkoutPlayer(workout(), 200)
        p.start()
        repeat(10) { p.tick() }
        p.adjustCurrentStep(60)
        assertEquals(120, p.snapshot().stepDurationS)
        assertEquals(110, p.snapshot().remainingInStepS)
        assertEquals(290, p.snapshot().totalRemainingS)
        p.adjustCurrentStep(-60)
        p.adjustCurrentStep(-60)
        // nie unter 5 s Restzeit
        assertEquals(15, p.snapshot().stepDurationS)
        assertEquals(5, p.snapshot().remainingInStepS)
        p.adjustCurrentStep(-60)
        assertEquals(15, p.snapshot().stepDurationS)
        repeat(5) { p.tick() }
        assertEquals(1, p.stepIndex)
    }

    @Test
    fun `Bias in Prozent und Watt wirkt auf alle Schritte`() {
        val p = WorkoutPlayer(workout(), 200)
        p.start()
        p.skipForward()
        p.adjustBiasPercent(5.0)
        p.adjustBiasWatts(-5.0)
        val s = p.snapshot()
        assertEquals(200.0, s.planTargetW!!, 1e-9)
        assertEquals(205.0, s.baseTargetW!!, 1e-9)
        assertEquals(100.0, s.nextTargetW!!, 1e-9) // 100 W · 1,05 − 5 W
        // Anzeige und Stimme nehmen diese Werte: mit Korrektur, in ganzen Watt
        assertEquals(StepTarget(205, 205), s.stepTarget)
        assertEquals(StepTarget(100, 100), s.nextTarget)
        p.resetBias()
        assertEquals(200.0, p.snapshot().baseTargetW!!, 1e-9)
        assertEquals(StepTarget(200, 200), p.snapshot().stepTarget)
    }

    @Test
    fun `Soll des Schritts reicht bei Rampen bis zum Ende, ueberspringt Schritte ohne Dauer und fehlt bei freier Fahrt`() {
        val w = Workout(
            "t", "Test", source = WorkoutSource.FILE_ZWO,
            steps = listOf(
                WorkoutStep("Rampe", 60, PowerSpec.PercentFtp(50.0), PowerSpec.PercentFtp(75.0)),
                WorkoutStep("leer", 0, PowerSpec.PercentFtp(300.0)),
                WorkoutStep("frei", 60, null),
                WorkoutStep("Aus", 60, PowerSpec.Watts(133.3)),
            ),
        )
        val p = WorkoutPlayer(w, 250)
        p.adjustBiasPercent(10.0)
        p.start()
        repeat(30) { p.tick() }
        var s = p.snapshot()
        assertEquals("unabhängig von der Stelle in der Rampe", StepTarget(138, 206), s.stepTarget)
        assertEquals("der Schritt ohne Dauer zählt nicht", 2, s.nextStepIndex)
        assertNull(s.nextTarget)
        p.skipForward()
        s = p.snapshot()
        assertNull(s.stepTarget)
        assertEquals(StepTarget(147, 147), s.nextTarget)
    }

    @Test
    fun `freies ERG laeuft offen mit manueller Leistung`() {
        val p = WorkoutPlayer(RampTestGenerator.freeErg(150), 250)
        p.start()
        repeat(500) { assertTrue(p.tick().isEmpty()) }
        var s = p.snapshot()
        assertEquals(150.0, s.baseTargetW!!, 1e-9)
        assertNull(s.remainingInStepS)
        assertNull(s.totalRemainingS)
        p.manualTargetW = 180.0
        s = p.snapshot()
        assertEquals(180.0, s.baseTargetW!!, 1e-9)
        assertEquals(500, s.totalElapsedS)
        assertEquals(listOf(PlayerEvent.Finished), p.stop())
    }
}

class WorkoutSourcesTest {

    @Test
    fun `Stufentest - Einfahren, 6-Minuten-Stufen mit fester Steigerung, Ausfahren`() {
        val w = RampTestGenerator.generate(250, RampTestConfig(stepWatts = 20))
        assertEquals(StepKind.WARMUP, w.steps.first().kind)
        assertEquals(600, w.steps.first().durationS)
        assertEquals(StepKind.COOLDOWN, w.steps.last().kind)
        val stages = w.steps.filter { it.kind == StepKind.WORK }
        assertTrue(stages.all { it.durationS == 360 })
        val watts = stages.map { it.start!!.watts(250) }
        assertEquals(130.0, watts.first(), 1e-9) // 52,5 % von 250 W, auf 5 W gerundet
        assertTrue(watts.zipWithNext().all { (a, b) -> b - a == 20.0 })
        assertTrue(watts.last() <= 325.0 && watts.last() > 300.0)
        assertTrue(w.steps.all { it.hrPlus == false })

        val w15 = RampTestGenerator.generate(250, RampTestConfig(stepWatts = 15))
        assertTrue(w15.steps.size > w.steps.size)
    }

    @Test
    fun `ZWO mit Rampen, Intervallblock und freier Fahrt`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <workout_file>
              <author>Test</author>
              <name>4x4 VO2</name>
              <description>Vier mal vier Minuten</description>
              <sportType>bike</sportType>
              <workout>
                <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.75"/>
                <SteadyState Duration="300" Power="0.65" Cadence="90"/>
                <IntervalsT Repeat="4" OnDuration="240" OffDuration="180" OnPower="1.15" OffPower="0.5"/>
                <FreeRide Duration="120"/>
                <Ramp Duration="60" PowerLow="0.6" PowerHigh="0.9"/>
                <Cooldown Duration="300" PowerLow="0.65" PowerHigh="0.4">
                  <textevent timeoffset="10" message="Locker ausrollen"/>
                </Cooldown>
              </workout>
            </workout_file>
        """.trimIndent()
        val w = WorkoutFileImporter.parse("C:\\Workouts\\4x4 VO2.zwo", xml)
        assertEquals("4x4 VO2", w.name)
        assertEquals("Vier mal vier Minuten", w.description)
        assertEquals(WorkoutSource.FILE_ZWO, w.source)
        assertEquals("file-4x4-vo2-zwo", w.id)
        assertEquals(1 + 1 + 8 + 1 + 1 + 1, w.steps.size)
        assertEquals(600 + 300 + 4 * 420 + 120 + 60 + 300, w.totalDurationS)

        val warmup = w.steps[0]
        assertEquals(StepKind.WARMUP, warmup.kind)
        assertEquals(PowerSpec.PercentFtp(45.0), warmup.start)
        assertEquals(PowerSpec.PercentFtp(75.0), warmup.end)
        assertEquals(90, w.steps[1].cadenceLow)
        assertEquals("Intervall 1/4", w.steps[2].name)
        assertEquals(115.0, (w.steps[2].start as PowerSpec.PercentFtp).pct, 1e-9)
        assertEquals(StepKind.RECOVERY, w.steps[3].kind)
        assertNull(w.steps[10].start)
        assertEquals(StepKind.RAMP, w.steps[11].kind)
        val cooldown = w.steps.last()
        assertEquals(65.0, (cooldown.start as PowerSpec.PercentFtp).pct, 1e-9)
        assertEquals(40.0, (cooldown.end as PowerSpec.PercentFtp).pct, 1e-9)
        assertEquals("Locker ausrollen", cooldown.text)

        val stats = w.stats(250)
        assertEquals(w.totalDurationS, stats.durationS)
        assertTrue(stats.tss!! > 40.0 && stats.tss!! < 90.0)
    }

    @Test
    fun `ERG in Watt und MRC in Prozent`() {
        val erg = """
            [COURSE HEADER]
            VERSION = 2
            UNITS = ENGLISH
            DESCRIPTION = Sweetspot 2x10
            FILE NAME = sst.erg
            FTP = 250
            MINUTES WATTS
            [END COURSE HEADER]
            [COURSE DATA]
            0.00	100
            5.00	150
            5.00	225
            15.00	225
            15.00	125
            20.00	125
            [END COURSE DATA]
        """.trimIndent()
        val w = WorkoutFileImporter.parse("sst.erg", erg)
        assertEquals(WorkoutSource.FILE_ERG, w.source)
        assertEquals("sst", w.name)
        assertEquals(3, w.steps.size)
        assertEquals(1200, w.totalDurationS)
        assertTrue(w.steps[0].isRamp)
        assertEquals(PowerSpec.Watts(100.0), w.steps[0].start)
        assertEquals(PowerSpec.Watts(150.0), w.steps[0].end)
        assertEquals(600, w.steps[1].durationS)
        assertEquals(225.0, w.steps[1].targetW(10.0, 999)!!, 1e-9)

        val mrc = erg.replace("MINUTES WATTS", "MINUTES PERCENT").replace("FILE NAME = sst.erg", "FILE NAME = sst.mrc")
            .replace("225", "90").replace("125", "50").replace("150", "60").replace("\t100", "\t40")
        val m = WorkoutFileImporter.parse("sst.mrc", mrc)
        assertEquals(WorkoutSource.FILE_MRC, m.source)
        assertEquals(PowerSpec.PercentFtp(90.0), m.steps[1].start)
        assertEquals(180.0, m.steps[1].targetW(0.0, 200)!!, 1e-9)
        assertEquals(StepKind.RECOVERY, m.steps[2].kind)
    }

    @Test
    fun `mrc ohne MINUTES-Zeile gilt als Prozent, IntervalsT mit PowerOnLow und High als Rampe (Befund M5)`() {
        val mrc = """
            [COURSE HEADER]
            DESCRIPTION = ohne Einheitenzeile
            [END COURSE HEADER]
            [COURSE DATA]
            0.00	88
            10.00	88
            [END COURSE DATA]
        """.trimIndent()
        val m = WorkoutFileImporter.parse("ohne.mrc", mrc)
        assertEquals(WorkoutSource.FILE_MRC, m.source)
        assertEquals(PowerSpec.PercentFtp(88.0), m.steps[0].start)
        // .erg ohne Einheitenzeile bleibt Watt
        val e = WorkoutFileImporter.parse("ohne.erg", mrc)
        assertEquals(WorkoutSource.FILE_ERG, e.source)
        assertEquals(PowerSpec.Watts(88.0), e.steps[0].start)

        val zwo = """
            <workout_file><name>Rampenintervall</name><workout>
              <IntervalsT Repeat="2" OnDuration="60" OffDuration="30" PowerOnLow="0.9" PowerOnHigh="1.2" PowerOffLow="0.6" PowerOffHigh="0.4"/>
            </workout></workout_file>
        """.trimIndent()
        val z = WorkoutFileImporter.parse("r.zwo", zwo)
        assertEquals(4, z.steps.size)
        assertEquals(PowerSpec.PercentFtp(90.0), z.steps[0].start)
        assertEquals(PowerSpec.PercentFtp(120.0), z.steps[0].end)
        assertTrue(z.steps[0].isRamp)
        assertEquals(StepKind.WORK, z.steps[0].kind)
        assertEquals(PowerSpec.PercentFtp(60.0), z.steps[1].start)
        assertEquals(PowerSpec.PercentFtp(40.0), z.steps[1].end)
        assertEquals(StepKind.RECOVERY, z.steps[1].kind)
        // OnPower allein bleibt konstant
        val k = WorkoutFileImporter.parse("k.zwo", zwo.replace("""PowerOnLow="0.9" PowerOnHigh="1.2"""", """OnPower="1.1""""))
        assertEquals(220.0, k.steps[0].targetW(30.0, 200)!!, 1e-9)
        assertFalse(k.steps[0].isRamp)
    }

    @Test
    fun `fehlerhafte Dateien werden mit klarer Meldung abgelehnt`() {
        for ((name, content) in listOf("a.zwo" to "<kein xml", "b.zwo" to "<workout_file/>", "c.erg" to "nichts", "d.txt" to "x")) {
            try {
                WorkoutFileImporter.parse(name, content)
                fail("$name hätte scheitern müssen")
            } catch (e: WorkoutParseException) {
                assertFalse(e.message.isNullOrBlank())
            }
        }
    }

    @Test
    fun `unplausible Werte werden abgelehnt, Abschnitte ohne Dauer gemeldet (Befund M10)`() {
        fun zwo(body: String) = "<workout_file><name>x</name><workout>$body</workout></workout_file>"
        val erg = { data: String -> "[COURSE HEADER]\nMINUTES WATTS\n[END COURSE HEADER]\n[COURSE DATA]\n$data\n[END COURSE DATA]" }
        val rejected = mapOf(
            "nan.zwo" to zwo("""<SteadyState Duration="600" Power="NaN"/>"""),
            "negativ.zwo" to zwo("""<SteadyState Duration="600" Power="-0.5"/>"""),
            "watt.zwo" to zwo("""<SteadyState Duration="600" Power="250"/>"""),
            "ohne_leistung.zwo" to zwo("""<SteadyState Duration="600"/>"""),
            "wiederholungen.zwo" to zwo("""<IntervalsT Repeat="1000000" OnDuration="30" OffDuration="30" OnPower="1.2" OffPower="0.5"/>"""),
            "dauer.zwo" to zwo("""<SteadyState Duration="99999999999" Power="0.8"/>"""),
            "zu_lang.zwo" to zwo("""<SteadyState Duration="30000" Power="0.8"/>"""),
            "unsortiert.erg" to erg("0 100\n10 100\n5 200\n15 200"),
            "negativ.erg" to erg("0 -100\n10 -100"),
            "zu_hoch.erg" to erg("0 5000\n10 5000"),
            "text.erg" to erg("0 100\nzehn 100"),
        )
        for ((name, content) in rejected) {
            try {
                WorkoutFileImporter.parse(name, content)
                fail("$name hätte scheitern müssen")
            } catch (e: WorkoutParseException) {
                assertFalse(name, e.message.isNullOrBlank())
            }
        }
        val skipped = ArrayList<String>()
        val w = WorkoutFileImporter.parse(
            "teile.zwo",
            zwo("""<SteadyState Duration="0" Power="0.8"/><Unbekannt Duration="60"/><SteadyState Duration="600" Power="0.8"/>"""),
            skipped,
        )
        assertEquals(1, w.steps.size)
        assertEquals(2, skipped.size)
        // Sprung (zwei Punkte zur selben Minute) bleibt erlaubt
        assertEquals(900, WorkoutFileImporter.parse("ok.erg", erg("0 100\n5 100\n5 200\n15 200")).totalDurationS)
    }

    @Test
    fun `Intervals-Kalendereintrag mit Wiederholungen, Rampe, Zonen und HF-Ziel`() {
        val json = """
        {
          "id": 48211234, "category": "WORKOUT", "type": "Ride", "name": "SST 3x12",
          "description": "Sweetspot", "start_date_local": "2026-12-16T00:00:00",
          "workout_doc": {
            "duration": 4500,
            "steps": [
              {"duration": 600, "warmup": true, "ramp": true, "power": {"start": 50, "end": 75, "units": "%ftp"},
               "_power": {"start": 142.5, "end": 213.75}, "text": "Einrollen"},
              {"reps": 3, "text": "3x", "steps": [
                 {"duration": 720, "power": {"value": 90, "units": "%ftp"}, "_power": {"value": 256.5},
                  "cadence": {"start": 85, "end": 95, "units": "rpm"}},
                 {"duration": 300, "power": {"start": 50, "end": 60, "units": "%ftp"}}
              ]},
              {"duration": 600, "power": {"value": 2, "units": "power_zone"}, "_power": {"start": 160, "end": 214},
               "hr": {"value": 80, "units": "%lthr"}, "_hr": {"value": 132}},
              {"duration": 300, "power": {"value": 180, "units": "w"}},
              {"duration": 120, "freeride": true},
              {"duration": 300, "cooldown": true, "power": {"value": 45, "units": "%ftp"}},
              {"distance": 1000, "power": {"value": 80, "units": "%ftp"}}
            ]
          }
        }
        """.trimIndent()
        val event = Json.parseToJsonElement(json).jsonObject
        val athlete = AthleteProfile(ftpW = 285, lthr = 165)
        val w = IcuWorkoutParser.parseEvent(event, athlete)!!

        assertEquals("icu-48211234", w.id)
        assertEquals("SST 3x12", w.name)
        assertEquals("2026-12-16", w.plannedDate)
        assertEquals(WorkoutSource.INTERVALS_ICU, w.source)
        assertEquals(1 + 6 + 4, w.steps.size) // der Schritt ohne Dauer entfällt
        assertEquals(600 + 3 * 1020 + 600 + 300 + 120 + 300, w.totalDurationS)

        val warmup = w.steps[0]
        assertEquals(StepKind.WARMUP, warmup.kind)
        assertEquals("Einrollen", warmup.name)
        assertEquals(PowerSpec.PercentFtp(50.0), warmup.start)
        assertEquals(PowerSpec.PercentFtp(75.0), warmup.end)

        val work = w.steps[1]
        assertEquals(PowerSpec.PercentFtp(90.0), work.start)
        assertEquals(256.5, work.targetW(100.0, athlete.ftpW)!!, 1e-9)
        assertEquals(85, work.cadenceLow)
        assertEquals(95, work.cadenceHigh)
        assertTrue(work.name.endsWith("1/3"))
        assertTrue(w.steps[5].name.endsWith("3/3"))

        // Zielspanne ohne Rampe → Mitte
        assertEquals(PowerSpec.PercentFtp(55.0), w.steps[2].start)
        assertFalse(w.steps[2].isRamp)
        assertEquals(StepKind.RECOVERY, w.steps[2].kind)

        // Zone: aufgelöste Watt, HF-Ziel aus dem aufgelösten Wert
        val zone = w.steps[7]
        assertEquals(PowerSpec.Watts(187.0), zone.start)
        assertEquals(132, zone.hrHighBpm)
        assertEquals(PowerSpec.Watts(180.0), w.steps[8].start)
        assertNull(w.steps[9].start)
        assertEquals(StepKind.FREE, w.steps[9].kind)
        assertEquals(StepKind.COOLDOWN, w.steps[10].kind)
    }

    @Test
    fun `Intervals-Eintraege ohne Rad-Workout werden uebergangen`() {
        val athlete = AthleteProfile()
        fun event(s: String) = Json.parseToJsonElement(s).jsonObject
        assertNull(IcuWorkoutParser.parseEvent(event("""{"id":1,"category":"NOTE","name":"x"}"""), athlete))
        assertNull(
            IcuWorkoutParser.parseEvent(
                event("""{"id":2,"category":"WORKOUT","type":"Run","workout_doc":{"steps":[{"duration":60,"power":{"value":50,"units":"%ftp"}}]}}"""),
                athlete,
            ),
        )
        assertNull(IcuWorkoutParser.parseEvent(event("""{"id":3,"category":"WORKOUT","type":"Ride","workout_doc":{"steps":[]}}"""), athlete))
        assertNull(IcuWorkoutParser.parseEvent(event("""{"id":4,"category":"WORKOUT","type":"Ride"}"""), athlete))

        // Zone ohne aufgelöste Watt und HF in % der Schwelle: aus dem Profil gerechnet
        val w = IcuWorkoutParser.parseEvent(
            event(
                """{"id":5,"category":"WORKOUT","type":"VirtualRide","name":null,"workout_doc":{"steps":[
                   {"duration":600,"power":{"value":2,"units":"power_zone"},"hr":{"start":70,"end":80,"units":"%lthr"}}]}}""",
            ),
            AthleteProfile(ftpW = 200, lthr = 160),
        )!!
        assertEquals("Workout", w.name)
        assertEquals(PowerSpec.PercentFtp(65.0), w.steps[0].start)
        assertEquals(112, w.steps[0].hrLowBpm)
        assertEquals(128, w.steps[0].hrHighBpm)
    }

    @Test
    fun `H5 Intervals-Workout ausserhalb der Importgrenzen wird abgelehnt, ohne erst alles auszurollen`() {
        val athlete = AthleteProfile(ftpW = 250)
        fun event(steps: String) = Json.parseToJsonElement(
            """{"id":9,"category":"WORKOUT","type":"Ride","workout_doc":{"steps":[$steps]}}""",
        ).jsonObject
        fun rejected(steps: String): Boolean = try {
            IcuWorkoutParser.parseEvent(event(steps), athlete)
            false
        } catch (e: WorkoutParseException) {
            true
        }
        val leaf = """{"duration":10,"power":{"value":50,"units":"%ftp"}}"""
        // 100 × 100 Wiederholungen = 10 000 Abschnitte (Grenze 2000)
        assertTrue(rejected("""{"reps":100,"steps":[{"reps":100,"steps":[$leaf]}]}"""))
        // drei Ebenen = eine Million Abschnitte: muss sofort abbrechen statt den Speicher zu füllen
        val started = System.nanoTime()
        assertTrue(rejected("""{"reps":100,"steps":[{"reps":100,"steps":[{"reps":100,"steps":[$leaf]}]}]}"""))
        assertTrue("schnell abgebrochen", System.nanoTime() - started < 2_000_000_000L)
        // unplausible Leistung
        assertTrue(rejected("""{"duration":60,"power":{"value":99999,"units":"w"}}"""))
        assertTrue(rejected("""{"duration":60,"power":{"value":-50,"units":"w"}}"""))
        // Gesamtdauer über 12 h
        assertTrue(rejected("""{"reps":13,"steps":[{"duration":3600,"power":{"value":50,"units":"%ftp"}}]}"""))
        // Grenzfall: genau 2000 Abschnitte sind erlaubt
        assertFalse(rejected("""{"reps":20,"steps":[{"reps":100,"steps":[$leaf]}]}"""))
    }
}
