package de.ergcockpit.ui

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.FtpTestKind
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.engine.EngineConfig
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.engine.TrainerData
import de.ergcockpit.core.ftptest.FtpTestProtocols
import de.ergcockpit.core.workout.FreeErg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Was das Cockpit während der beiden FTP-Tests anzeigt, aus dem echten Zustand der Engine. */
class FtpTestTextTest {

    private val athlete = AthleteProfile(ftpW = 250)

    /**
     * Fährt einen Test in virtueller Zeit mit 90 rpm; ohne ERG-Soll werden im Sprint 583 W und im Zeitfahren 335 W getreten, im
     * Vorlauf [rolling] – 0 W heißt, es gibt nichts zu messen.
     */
    private inner class Ride(val workout: Workout) {
        val engine = RideEngine(workout, EngineConfig(athlete, softStartSeconds = 0))
        var now = 1_797_000_000_000L
        var stopped = false
        var rolling = 0
        val state: RideState get() = engine.currentState()
        val phase get() = state.player?.step?.testPhase
        val card get() = testView(state)!!
        val headline get() = testHeadline(state)

        fun run(seconds: Int): Ride {
            repeat(seconds) {
                now += 1000
                val power = if (stopped) 0 else when (phase) {
                    TestPhase.SPRINT -> 583
                    TestPhase.TRIAL -> 335
                    TestPhase.LEAD_IN -> rolling
                    else -> state.targetW ?: 0
                }
                engine.onTrainerData(TrainerData(now, power, 90.0, null))
                engine.tick(now)
            }
            return this
        }

        fun runTo(wanted: TestPhase, more: Int = 0): Ride {
            while (phase != wanted) run(1)
            return run(more)
        }

        fun lines() = card.cardLines.map { (it.label + " " + it.value).trim() }
        fun time() = timeView(state).cardLines.map { (it.label + " " + it.value).trim() }
    }

    private fun rpo() = Ride(FtpTestProtocols.rpo(250)).apply {
        run(1)
        engine.start()
    }

    private fun ramp() = Ride(FtpTestProtocols.ramp(250)).apply {
        run(1)
        engine.start()
    }

    @Test
    fun `vor dem Start steht das Ziel des Tests, danach nur noch die Kopfzeile`() {
        val ride = Ride(FtpTestProtocols.rpo(250)).run(1)
        assertNull(ride.headline)
        assertEquals(ride.workout.description, cockpitNote(ride.workout, ride.state, pinned = false, dismissedAtStep = -1)!!.text)
        assertEquals("FTP bisher", ride.card.title)
        assertEquals("250", ride.card.value)
        ride.engine.start()
        repeat(48 * 60 - 1) {
            ride.run(1)
            assertNotNull("Sekunde $it: immer eine Anweisung", ride.headline)
            assertNull(cockpitNote(ride.workout, ride.state, pinned = true, dismissedAtStep = -1))
        }
    }

    @Test
    fun `RPO - Anweisungen wie vorgegeben, Countdown vor jedem Phasenwechsel`() {
        val ride = rpo()
        ride.run(305)
        assertEquals("Hohe Trittfrequenz 105–115 rpm!", ride.headline!!.text)
        val leadIn = TestPhase.LEAD_IN to "Vorlauf ohne ERG: gleichmäßig weiterrollen, die App misst den Gang."
        val texts = listOf(
            leadIn,
            TestPhase.SPRINT to "60 Sekunden ALL-OUT – kein Pacing, alles geben!",
            TestPhase.RECOVERY to "Aktive Erholung für vollständigen Laktatabbau – sehr locker treten.",
            leadIn,
            TestPhase.TRIAL to "12 Minuten gleichmäßig am Limit – kontrolliert anfahren, nicht überpacen!",
            TestPhase.COOLDOWN to "Test fertig – locker ausfahren, jederzeit beendbar.",
        )
        for ((phase, text) in texts) {
            val before = ArrayList<TestHeadline>()
            while (ride.phase != phase) {
                before += ride.headline!!
                ride.run(1)
            }
            val name = ride.state.player!!.step!!.name
            assertEquals((5 downTo 1).map { TestHeadline("In $it s: $name", urgent = true) }, before.takeLast(5))
            assertEquals(TestHeadline(text), ride.headline)
        }
    }

    @Test
    fun `RPO - All-out zeigt Steigung statt Soll und das Mittel des Blocks`() {
        val ride = rpo().runTo(TestPhase.SPRINT, 10)
        assertEquals(listOf("Steigung 3,0 %", "danach Aktive Erholung", "100 W · 19:30"), ride.time())
        assertEquals("Ø 1 min", ride.card.title)
        assertEquals("583", ride.card.value)
        val power = powerView(ride.state)
        assertEquals("Watt · Ø" to "583", power.ringUnit.label to power.ringUnit.value)
        ride.engine.adjustGrade(0.5)
        assertEquals("Steigung 3,5 %", ride.run(1).time().first())

        ride.runTo(TestPhase.RECOVERY, 10)
        assertEquals(listOf("100 W", "danach Vorlauf", "ohne ERG · 0:30"), ride.time())
        assertEquals("583", ride.card.value)
        assertEquals(listOf("Abzug 5 % 29,2 W"), ride.lines())
        assertEquals("im ERG-Modus wieder das Soll", "Watt · Soll", powerView(ride.state).ringUnit.label)
    }

    @Test
    fun `RPO - Vorlauf zeigt, ob der Gang passt und was er bei Zieltrittfrequenz verlangen wird`() {
        val ride = rpo().apply { rolling = 140 }.runTo(TestPhase.LEAD_IN) // 42×16
        assertEquals("Gang", ride.card.title)
        assertEquals("–" to "misst …", ride.card.value to ride.card.chip!!.text)
        assertEquals(listOf("Ziel bei 100 rpm 500 W", "Startsteigung 3,0 %", "Entfaltung – m"), ride.lines())
        assertEquals(TestHeadline(FtpTestProtocols.LEAD_IN_TEXT), ride.headline)
        assertEquals(listOf("Steigung 0,0 %", "danach 1 min All-out", "ohne ERG · 1:00"), ride.time())

        ride.run(8)
        assertEquals(500.0, ride.card.value.toDouble(), 5.0)
        assertEquals("passt", ride.card.chip!!.text)
        assertEquals(listOf("Ziel bei 100 rpm 500 W", "Startsteigung 4,1 %", "Entfaltung 5,5 m"), ride.lines())
        assertEquals(TestHeadline("Gang passt – locker weiterrollen, die Steigung kommt mit dem Countdown."), ride.headline)
        assertNull("im Vorlauf läuft kein Mittel", blockMeanW(ride.state))

        ride.rolling = 35 // 42×28
        ride.run(6)
        assertEquals("zu leicht", ride.card.chip!!.text)
        assertEquals(TestHeadline("Gang zu leicht für den All-out – bitte schwerer schalten.", urgent = true), ride.headline)
        ride.runTo(TestPhase.SPRINT)
        assertEquals("die größte Steigung, die von selbst kommt", "Steigung 8,0 %", ride.time().first())
        assertEquals("Ø 1 min", ride.card.title)

        ride.rolling = 480 // 42×10
        ride.runTo(TestPhase.LEAD_IN, 8)
        assertEquals("Ziel bei 95 rpm 275 W", ride.lines().first())
        assertEquals("zu schwer", ride.card.chip!!.text)
        assertTrue(ride.headline!!.urgent)
    }

    @Test
    fun `RPO - ohne erkannten Gang gilt die Startsteigung nach Plan`() {
        val ride = rpo().runTo(TestPhase.LEAD_IN, 26)
        assertEquals("–" to "unbekannt", ride.card.value to ride.card.chip!!.text)
        assertEquals("Steigung 3,0 %", ride.time().first())
        assertEquals("In 4 s: 1 min All-out", ride.headline!!.text)
    }

    @Test
    fun `RPO - im Zeitfahren laeuft die FTP mit, danach steht das Ergebnis`() {
        val ride = rpo().runTo(TestPhase.TRIAL, 100)
        assertEquals("FTP live", ride.card.title)
        assertEquals("306", ride.card.value)
        assertEquals("+56 W", ride.card.chip!!.text)
        assertEquals(listOf("Ø 12 min 335 W", "Ø 1 min 583 W", "Abzug 5 % 29,2 W"), ride.lines())
        ride.runTo(TestPhase.COOLDOWN, 3)
        assertEquals("Neue FTP", ride.card.title)
        assertEquals("306", ride.card.value)
        assertEquals("+56 W", ride.card.chip!!.text)
    }

    @Test
    fun `RPO - abgebrochen heisst unvollstaendig und zeigt keine neue FTP`() {
        val ride = rpo().runTo(TestPhase.TRIAL, 100)
        ride.engine.endTest()
        ride.run(1)
        assertEquals(TestPhase.COOLDOWN, ride.phase)
        assertEquals("–", ride.card.value)
        assertEquals("unvollständig", ride.card.chip!!.text)
        assertEquals(TestHeadline("Test unvollständig – locker ausfahren, jederzeit beendbar.", urgent = true), ride.headline)
    }

    @Test
    fun `Pause im Testblock wird angemahnt, danach bleibt der Test als ungueltig markiert`() {
        val ride = rpo().runTo(TestPhase.SPRINT, 20)
        ride.engine.pause()
        ride.run(8)
        assertEquals(TestHeadline("Pause im Testblock – ab 5 s zählt der Test nicht mehr.", urgent = true), ride.headline)
        ride.engine.resume()
        ride.runTo(TestPhase.RECOVERY, 5)
        assertEquals("ungültig", ride.card.chip!!.text)
        assertTrue(ride.headline!!.urgent)
        assertEquals("Der Testblock war durch eine Pause unterbrochen.", ride.headline!!.text)
    }

    @Test
    fun `Rampe - Stufe, beste Minute und FTP laufen mit, bei Tretpause zaehlt der Auto-Stopp herunter`() {
        val ride = ramp().runTo(TestPhase.RAMP, 30)
        assertEquals("ohne volle Minute noch keine FTP", "–", ride.card.value)
        assertEquals(FtpTestProtocols.RAMP_TEXT, ride.headline!!.text)
        assertEquals("Stufe 1 · 100 W", timeView(ride.state).title)
        assertEquals(listOf("100 W", "danach Stufe 2 · 120 W", "120 W · 1:00"), ride.time())
        ride.run(12 * 60)
        assertEquals("FTP live", ride.card.title)
        // 30 s bei 320 W und 30 s bei 340 W, die erste Sekunde je Stufe noch mit dem alten Soll
        assertEquals(330.0 * 0.75, ride.card.value.toDouble(), 1.0)
        assertEquals("Stufe 13 340 W", ride.lines()[1])
        ride.stopped = true
        assertEquals(TestHeadline("Keine Leistung – Test endet in 8 s", urgent = true), ride.run(3).headline)
        ride.run(8)
        assertEquals(TestPhase.COOLDOWN, ride.phase)
        assertEquals("Neue FTP", ride.card.title)
        assertEquals(TestHeadline("Test fertig – locker ausfahren, jederzeit beendbar."), ride.headline)
    }

    @Test
    fun `Pulskarte - im Test ruht HR+ und zeigt in keiner Phase eine Grenze, sonst schon`() {
        fun view(engine: RideEngine) = heartView(engine.currentState(), athlete)
        fun texts(lines: List<Line>) = lines.map { (it.label + " " + it.value).trim() }
        val config = EngineConfig(athlete, hrPlusEnabled = true, softStartSeconds = 0)
        for (workout in listOf(FtpTestProtocols.rpo(250), FtpTestProtocols.ramp(250))) {
            val engine = RideEngine(workout, config)
            var now = 1_797_000_000_000L
            engine.start()
            // RPO bis ins Ausfahren, Rampe über zehn Stufen (die letzte ist offen und endet nie von selbst)
            repeat(if (workout.ftpTest == FtpTestKind.RAMP) 15 * 60 else 44 * 60) {
                now += 1000
                engine.onTrainerData(TrainerData(now, engine.currentState().targetW ?: 300, 90.0, null))
                engine.tick(now)
                val heart = view(engine)
                assertEquals(listOf("HR+ ruht", "im FTP-Test"), texts(heart.cardLines).take(2))
                assertEquals("HR+ ruht · Test", texts(heart.flatLines).first())
                assertEquals("bpm", heart.ringUnit.label)
                assertNull("kein Grenzstrich", heart.bar.tick)
            }
        }
        val free = RideEngine(FreeErg.workout(200), config)
        free.start()
        free.tick(1_797_000_000_000L)
        assertEquals("HR+ ${config.hrPlus.limitBpm} fest", texts(view(free).cardLines).first())
        assertEquals("bpm · Grenze", view(free).ringUnit.label)
        assertNotNull(view(free).bar.tick)
    }

    @Test
    fun `andere Einheiten bekommen weder Testkarte noch Anweisung`() {
        val engine = RideEngine(FreeErg.workout(125), EngineConfig(athlete))
        engine.start()
        engine.tick(1_797_000_000_000L)
        assertNull(testView(engine.currentState()))
        assertNull(testHeadline(engine.currentState()))
        assertNull(blockMeanW(engine.currentState()))
    }

    @Test
    fun `Plan zeigt All-outs mit der erwarteten Leistung und die letzte Stufe so breit wie die anderen`() {
        val rpo = planFrom(FtpTestProtocols.rpo(250), athlete)
        assertEquals(48 * 60, rpo.last().toS)
        assertTrue("kein Block ohne Höhe", rpo.none { it.fromW.isNaN() || it.toW.isNaN() })
        assertEquals(listOf(500f, 275f), rpo.filter { it.toS - it.fromS == 60 || it.toS - it.fromS == 720 }.map { it.fromW })
        val ramp = planFrom(FtpTestProtocols.ramp(250), athlete).drop(1).dropLast(1)
        assertEquals(setOf(60), ramp.map { it.toS - it.fromS }.toSet())
        assertEquals("freies ERG bleibt zehn Minuten breit", 600, planFrom(FreeErg.workout(125), athlete).single().toS)
    }

    @Test
    fun `Unterschied mit Vorzeichen`() {
        assertEquals(listOf("+28 W", "−5 W", "±0 W"), listOf(28, -5, 0).map(::signedWatts))
    }
}
