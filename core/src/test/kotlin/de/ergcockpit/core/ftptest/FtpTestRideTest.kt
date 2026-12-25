package de.ergcockpit.core.ftptest

import de.ergcockpit.core.control.HrPlusConfig
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.engine.DeviceInfo
import de.ergcockpit.core.engine.EngineConfig
import de.ergcockpit.core.engine.HeartPacket
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.TickResult
import de.ergcockpit.core.engine.TrainerData
import de.ergcockpit.core.engine.Transport
import de.ergcockpit.core.fit.DecodedFit
import de.ergcockpit.core.fit.FitExporter
import de.ergcockpit.core.link.FtmsTrainerLink
import de.ergcockpit.core.link.TrainerCommand
import de.ergcockpit.core.link.execute
import de.ergcockpit.core.link.ftmsDevice
import de.ergcockpit.core.link.trainerCommand
import de.ergcockpit.core.physics.PhysicsParams
import de.ergcockpit.core.protocol.BleUuids
import de.ergcockpit.core.protocol.HeartRateMeasurement
import de.ergcockpit.core.sim.SimGear
import de.ergcockpit.core.sim.SimTrainer
import de.ergcockpit.core.sound.CueSounds
import de.ergcockpit.core.workout.PlayerStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.roundToInt

/** Beide FTP-Tests durch die ganze Engine: Betriebsart des Trainers, Ablauf, Bedienung, Zwischenstand, Runden. */
class FtpTestRideTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185)

    /** Fährt [workout] in virtueller Zeit; [power] liefert die gemessene Leistung der kommenden Sekunde. */
    private inner class Ride(
        workout: Workout,
        config: EngineConfig = EngineConfig(athlete, softStartSeconds = 0),
        val power: Ride.() -> Int? = { ergW ?: allOut[phase] ?: 0 },
    ) {
        val engine = RideEngine(workout, config)
        val allOut = mapOf(TestPhase.SPRINT to 583, TestPhase.TRIAL to 335)

        /** zuletzt gesendetes Kommando und seine Leistung */
        var mode: TrainerCommand? = null
        val ergW get() = (mode as? TrainerCommand.Erg)?.watts
        val phase get() = engine.currentState().player?.step?.testPhase
        var released = false
        var now = 1_797_000_000_000L
        val results = ArrayList<TickResult>()
        val commands = ArrayList<Pair<Int, TrainerCommand>>() // (Sekunde, Kommando)
        val events get() = results.flatMap { it.events }
        val state get() = results.last().state
        val test get() = state.ftpTest!!

        fun second(): TickResult {
            now += 1000
            power()?.let { engine.onTrainerData(TrainerData(now, it, 90.0, null)) }
            engine.onHeartRate(HeartPacket(now, HeartRateMeasurement(150, true, null, listOf(400.0))))
            val r = engine.tick(now)
            results += r
            r.trainerCommand(released)?.let {
                released = it == TrainerCommand.FreeRide
                mode = it
                commands += results.size to it
            }
            return r
        }

        fun run(seconds: Int) = repeat(seconds) { second() }

        /** Fährt weiter, bis die Phase [wanted] beginnt, und liefert die Zahl der Sekunden dahin. */
        fun runTo(wanted: TestPhase): Int {
            var n = 0
            do {
                second()
                n++
            } while (state.player?.step?.testPhase != wanted && n < 10_000)
            return n
        }
    }

    private fun rpo(config: EngineConfig = EngineConfig(athlete, softStartSeconds = 0)) =
        Ride(FtpTestProtocols.rpo(250), config).apply { engine.start() }

    private fun ramp(ftp: Int = 250, config: RampConfig = RampConfig(), power: Ride.() -> Int? = { ergW ?: 0 }) =
        Ride(FtpTestProtocols.ramp(ftp, config), EngineConfig(athlete.copy(ftpW = ftp), softStartSeconds = 0), power).apply { engine.start() }

    // ---- Betriebsart ----

    @Test
    fun `RPO - All-outs und ihr Vorlauf laufen gegen eine Steigung, alles andere im ERG-Modus`() {
        val ride = rpo()
        val seconds = ArrayList<Pair<TestPhase, TrainerCommand>>()
        while (ride.engine.status != PlayerStatus.FINISHED) {
            ride.second()
            // Betriebsart, die nach diesem Takt für die kommende Sekunde gilt
            if (ride.engine.status == PlayerStatus.RUNNING) seconds += ride.phase!! to ride.mode!!
        }
        assertEquals("jede Sekunde der 48 min", 48 * 60 - 1, seconds.size)
        for ((phase, mode) in seconds) {
            val free = phase == TestPhase.LEAD_IN || phase == TestPhase.SPRINT || phase == TestPhase.TRIAL
            assertEquals("$phase fährt $mode", free, mode is TrainerCommand.Slope)
            assertEquals(!free, mode is TrainerCommand.Erg)
        }
        assertEquals("die Freigabe mit ERG-Ersatz kommt im Test nie vor", 0, ride.commands.count { it.second == TrainerCommand.FreeRide })

        // Reihenfolge der Betriebsarten: ERG · frei · ERG · frei · ERG
        val order = seconds.map { it.second is TrainerCommand.Slope }.fold(ArrayList<Boolean>()) { a, x -> a.apply { if (lastOrNull() != x) add(x) } }
        assertEquals(listOf(false, true, false, true, false), order)
    }

    @Test
    fun `RPO - umgeschaltet wird genau zum Phasenwechsel, spaetestens alle zehn Sekunden aufgefrischt`() {
        val ride = rpo()
        val starts = listOf(
            TestPhase.LEAD_IN to 570, TestPhase.SPRINT to 600, TestPhase.RECOVERY to 660,
            TestPhase.LEAD_IN to 1830, TestPhase.TRIAL to 1860, TestPhase.COOLDOWN to 2580,
        )
        for ((phase, at) in starts) {
            ride.runTo(phase)
            assertEquals(at, ride.results.size)
        }
        // Betriebsart oder Steigung wechselt; alles andere ist Auffrischung
        fun changes(from: Int, to: Int) = ride.commands.filter { it.first in from until to }.fold(ArrayList<Pair<Int, TrainerCommand>>()) { a, c ->
            a.apply { if (lastOrNull()?.second != c.second) add(c) }
        }
        assertEquals(
            "ERG aus und Ebene mit dem Vorlauf, Startsteigung mit dem Einzählen, ERG an mit der Erholung",
            listOf(570 to TrainerCommand.Slope(0.0), 595 to TrainerCommand.Slope(3.0), 660 to TrainerCommand.Erg(100)), changes(570, 1830),
        )
        assertEquals(
            listOf(1830 to TrainerCommand.Slope(0.0), 1855 to TrainerCommand.Slope(0.5), 2580 to TrainerCommand.Erg(100)), changes(1830, 2700),
        )
        assertTrue(ride.commands.map { it.first }.zipWithNext().all { (a, b) -> b - a <= 10 })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `RPO - am Trainer kommen 0x11 fuer die All-outs und 0x05 fuer den Rest an`() = runTest {
        val device = ftmsDevice()
        val link = FtmsTrainerLink(backgroundScope, "KICKR BIKE", Transport.BLE, { device }, clock = { testScheduler.currentTime })
        link.connect()
        runCurrent()
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertEquals(DeviceInfo("KICKR BIKE", Transport.BLE), link.info.value)

        val ride = rpo()
        val opcodes = HashMap<TestPhase, MutableSet<String>>()
        var last = ""
        while (ride.engine.status != PlayerStatus.FINISHED) {
            val before = ride.commands.size
            ride.second()
            if (ride.engine.status == PlayerStatus.FINISHED) break
            if (ride.commands.size > before) {
                assertTrue(link.execute(ride.commands.last().second, crr = 0.004, cwKgM = 0.2))
                last = device.writes.last { it.first == BleUuids.FTMS_CONTROL_POINT }.second
            }
            opcodes.getOrPut(ride.phase!!) { HashSet() } += last.take(2)
        }
        for (free in listOf(TestPhase.LEAD_IN, TestPhase.SPRINT, TestPhase.TRIAL)) assertEquals("$free", setOf("11"), opcodes[free])
        for (erg in listOf(TestPhase.WARMUP, TestPhase.RECOVERY, TestPhase.COOLDOWN)) assertEquals("$erg", setOf("05"), opcodes[erg])
        // 0,0 % im Vorlauf; 3,0 % = 300 → 2C 01; 0,5 % = 50 → 32 00
        val slopes = device.writes.map { it.second }.filter { it.startsWith("11") }.distinct()
        assertEquals(listOf("11 00 00 00 00 28 14", "11 00 00 2C 01 28 14", "11 00 00 32 00 28 14"), slopes)
    }

    @Test
    fun `Pause im All-out gibt den Trainer frei, danach gilt sofort wieder die Steigung`() {
        val ride = rpo()
        ride.runTo(TestPhase.TRIAL)
        ride.run(5)
        ride.engine.pause()
        ride.run(3)
        assertEquals(TrainerCommand.FreeRide, ride.mode)
        assertEquals("die Steigung bleibt in der Anzeige", 0.5, ride.state.gradePct!!, 1e-9)
        ride.engine.resume()
        ride.second()
        assertEquals(TrainerCommand.Slope(0.5), ride.mode)
    }

    @Test
    fun `nach einer Pause im All-out gibt es keinen ERG-Sanftanlauf, auch nicht in der Erholung`() {
        val ride = rpo(EngineConfig(athlete, softStartSeconds = 5))
        ride.runTo(TestPhase.SPRINT)
        ride.run(5)
        ride.engine.pause()
        ride.run(2)
        ride.engine.resume()
        ride.second()
        assertFalse(ride.state.softStartActive)
        ride.runTo(TestPhase.RECOVERY)
        assertEquals("sofort das volle Soll", TrainerCommand.Erg(100), ride.mode)
    }

    @Test
    fun `Rampe - durchgehend ERG, jede Minute eine Stufe mehr`() {
        val ride = ramp(config = RampConfig(startW = 120, stepW = 15))
        ride.runTo(TestPhase.RAMP)
        assertEquals(300, ride.results.size)
        for (stage in 0 until 8) {
            assertEquals(TrainerCommand.Erg(120 + 15 * stage), ride.mode)
            assertEquals(stage + 1, ride.state.player!!.stepIndex)
            ride.run(60)
        }
        assertTrue(ride.commands.all { it.second is TrainerCommand.Erg })
    }

    @Test
    fun `Rampe - eine zu niedrig hinterlegte FTP begrenzt das Soll nicht`() {
        val ride = ramp(ftp = 100)
        ride.runTo(TestPhase.RAMP)
        ride.run(13 * 60)
        assertEquals("über dem Dreifachen der FTP", TrainerCommand.Erg(360), ride.mode)
        assertEquals(0, ride.events.count { it is RideEvent.TargetCapped })
    }

    // ---- Zwischenstand und Ergebnis ----

    @Test
    fun `RPO - laufende Mittel, Hochrechnung und Ergebnis`() {
        val ride = rpo()
        ride.run(1)
        assertEquals(TestPhase.WARMUP, ride.test.phase)
        assertNull((ride.test.result as RpoResult).p1W)

        ride.runTo(TestPhase.SPRINT)
        ride.run(20)
        val sprint = ride.test.result as RpoResult
        assertEquals("Durchschnitt des laufenden Blocks", 583.0, sprint.p1W!!, 1e-9)
        assertNull("vor den 12 Minuten keine Hochrechnung", sprint.ftpW)

        ride.runTo(TestPhase.TRIAL)
        ride.run(100)
        val trial = ride.test.result as RpoResult
        assertEquals(335.0, trial.p12W!!, 1e-9)
        assertEquals("P12 − 5 % P1 in Echtzeit", 306, trial.ftpW)
        assertFalse(ride.test.finished)
        assertFalse(trial.valid)

        ride.runTo(TestPhase.COOLDOWN)
        assertTrue("mit dem Ende der 12 Minuten steht das Ergebnis", ride.test.finished)
        assertTrue(ride.test.result.valid)
        assertEquals(306, ride.test.result.ftpW)
        assertEquals("dieselbe Rechnung wie später in der Analyse", FtpTestEvaluator.evaluate(ride.engine.workout, ride.engine.samples), ride.test.result)
    }

    @Test
    fun `Uebernahme im Ausfahren aendert weder Vergleichswert noch Soll`() {
        val ride = rpo()
        ride.runTo(TestPhase.COOLDOWN)
        ride.engine.updateConfig { it.copy(athlete = it.athlete.copy(ftpW = 306)) }
        ride.run(5)
        assertEquals(250, ride.test.previousFtpW)
        assertEquals(306, ride.test.result.ftpW)
        assertEquals(100, ride.state.targetW)
    }

    @Test
    fun `Rampe - Ausbelastung per Knopf, FTP aus der besten Minute`() {
        val ride = ramp()
        ride.runTo(TestPhase.RAMP)
        ride.run(59)
        assertNull("vor der ersten vollen Minute kein Mittel", ride.test.result.ftpW)
        ride.run(13 * 60 + 1 + 30) // bis 30 s in Stufe 15
        val live = ride.test.result as RampResult
        assertEquals(15 to 380, live.stage to live.stageW)
        ride.engine.endTest()
        ride.second()
        assertEquals(TestPhase.COOLDOWN, ride.phase)
        assertEquals("sofortige Entlastung", TrainerCommand.Erg(100), ride.mode)
        assertTrue(ride.test.finished && ride.test.result.valid)
        assertEquals("30 s bei 360 W und 30 s bei 380 W", 370.0, (ride.test.result as RampResult).bestMinuteW!!, 1e-9)
        assertEquals(278, ride.test.result.ftpW)
    }

    @Test
    fun `Rampe endet von selbst, wenn laenger als zehn Sekunden nicht getreten wird`() {
        var pedaling = true
        val ride = ramp { if (pedaling) ergW else 0 }
        ride.runTo(TestPhase.RAMP)
        ride.run(200)
        pedaling = false
        ride.run(4)
        assertEquals("Vorwarnung mit Restzeit", 7, ride.test.stopInS)
        pedaling = true
        ride.second()
        assertNull("wer weiterfährt, fährt weiter", ride.test.stopInS)
        pedaling = false
        ride.run(10)
        assertEquals(TestPhase.RAMP, ride.phase)
        ride.second()
        assertEquals(TestPhase.COOLDOWN, ride.phase)
        assertTrue(ride.test.result.valid)
    }

    @Test
    fun `Rampe endet nicht wegen eines Funklochs und nicht vor der ersten Minute`() {
        var power: Int? = 0
        val ride = ramp { power }
        ride.runTo(TestPhase.RAMP)
        ride.run(59)
        assertEquals("vor 60 s gäbe es kein Ergebnis", TestPhase.RAMP, ride.phase)
        assertNull(ride.test.stopInS)

        power = 200
        ride.run(30)
        power = null
        ride.run(40)
        assertEquals("ohne Messwert ist nichts bewiesen", TestPhase.RAMP, ride.phase)
        assertNull(ride.test.stopInS)
    }

    // ---- Bedienung ----

    @Test
    fun `in den Testbloecken und im Vorlauf liegen Dauer und Soll fest`() {
        for (phase in listOf(TestPhase.LEAD_IN, TestPhase.SPRINT, TestPhase.TRIAL, TestPhase.RAMP)) {
            val ride = if (phase == TestPhase.RAMP) ramp() else rpo()
            ride.runTo(phase)
            ride.second()
            val before = ride.engine.currentState().player!!
            with(ride.engine) {
                adjustStep(60); adjustStep(-60); adjustBiasPercent(5.0); adjustBiasWatts(20.0); skipForward(); skipBack()
            }
            ride.second()
            val after = ride.state.player!!
            assertEquals("$phase", before.stepIndex, after.stepIndex)
            assertEquals(before.remainingInStepS!! - 1, after.remainingInStepS)
            assertEquals(before.baseTargetW, after.baseTargetW)
            assertEquals(0.0, after.biasPercent, 0.0)
            assertEquals(0.0, after.biasWatts, 0.0)
        }
    }

    @Test
    fun `die Steigung laesst sich im All-out sofort verstellen und bleibt in ihren Grenzen`() {
        val ride = rpo()
        ride.runTo(TestPhase.SPRINT)
        ride.engine.adjustGrade(1.0)
        ride.second()
        assertEquals(TrainerCommand.Slope(4.0), ride.mode)
        ride.engine.adjustGrade(-0.2)
        ride.second()
        assertEquals(TrainerCommand.Slope(3.8), ride.mode)
        assertEquals(3.8, ride.state.gradePct!!, 1e-9)
        repeat(40) { ride.engine.adjustGrade(1.0) }
        ride.second()
        assertEquals(TrainerCommand.Slope(15.0), ride.mode)

        ride.runTo(TestPhase.RECOVERY)
        assertNull(ride.state.gradePct)
        ride.engine.adjustGrade(1.0)
        ride.runTo(TestPhase.TRIAL)
        assertEquals("der zweite Block beginnt mit seiner eigenen Steigung", TrainerCommand.Slope(0.5), ride.mode)
    }

    @Test
    fun `Erholung von Hand verstellbar, eine Korrektur aus dem Einfahren gilt dort nicht mehr`() {
        val ride = rpo()
        ride.engine.adjustBiasPercent(10.0)
        ride.runTo(TestPhase.RECOVERY)
        assertEquals(100, ride.state.targetW)
        ride.engine.adjustBiasPercent(-10.0)
        ride.second()
        assertEquals(TrainerCommand.Erg(90), ride.mode)
    }

    @Test
    fun `Erholung abkuerzen fuehrt in den Vorlauf, der immer ganz gefahren wird`() {
        val ride = rpo()
        ride.runTo(TestPhase.RECOVERY)
        ride.run(300)
        ride.engine.skipForward()
        ride.second()
        assertEquals(TestPhase.LEAD_IN, ride.phase)
        assertEquals(29, ride.state.player!!.remainingInStepS)
        ride.engine.skipForward()
        ride.second()
        assertEquals("ein zweiter Druck springt nicht", 28, ride.state.player!!.remainingInStepS)
        assertEquals(28, ride.runTo(TestPhase.TRIAL))
        ride.runTo(TestPhase.COOLDOWN)
        assertTrue(ride.test.result.valid)
        assertEquals(listOf(TestNote.SHORT_RECOVERY), ride.test.result.notes)
    }

    @Test
    fun `Einfahren abkuerzen geht schrittweise, der erste Testblock kommt nie ohne Vorlauf`() {
        val ride = rpo()
        ride.second()
        repeat(7) { ride.engine.skipForward() }
        ride.second()
        assertEquals("Locker rollen", ride.state.player!!.step!!.name)
        ride.engine.skipBack()
        ride.second()
        assertEquals("zurück geht es nur im Einfahren", "Locker 3", ride.state.player!!.step!!.name)
        repeat(2) { ride.engine.skipForward() }
        ride.second()
        assertEquals(TestPhase.LEAD_IN, ride.phase)
        ride.engine.skipForward()
        ride.engine.skipBack()
        ride.second()
        assertEquals(TestPhase.LEAD_IN to 28, ride.phase to ride.state.player!!.remainingInStepS)

        val short = ramp()
        short.second()
        short.engine.skipForward()
        short.second()
        assertEquals("vor der Rampe bleiben 15 Sekunden", 14, short.state.player!!.remainingInStepS)
        short.engine.skipForward()
        short.second()
        assertEquals(TestPhase.WARMUP to 13, short.phase to short.state.player!!.remainingInStepS)
    }

    @Test
    fun `vor dem Start kuerzt Naechster nichts`() {
        val engine = RideEngine(FtpTestProtocols.ramp(250), EngineConfig(athlete))
        engine.skipForward()
        assertEquals(300, engine.tick(1_797_000_000_000L).state.player!!.stepDurationS)
    }

    @Test
    fun `abgebrochener Testblock fuehrt ins Ausfahren und gilt als unvollstaendig`() {
        val ride = rpo()
        ride.runTo(TestPhase.TRIAL)
        ride.run(400)
        ride.engine.endTest()
        ride.second()
        assertEquals(TestPhase.COOLDOWN, ride.phase)
        assertEquals(TrainerCommand.Erg(100), ride.mode)
        assertTrue(ride.test.finished)
        assertFalse(ride.test.result.valid)
        assertEquals(listOf(TestFault.TRIAL_INCOMPLETE), ride.test.result.faults)

        ride.engine.endTest()
        ride.second()
        assertEquals("im Ausfahren gibt es nichts mehr abzubrechen", 298, ride.state.player!!.remainingInStepS)
        ride.engine.stop()
        ride.second()
        assertEquals(PlayerStatus.FINISHED, ride.engine.status)
    }

    @Test
    fun `HR+ ruht im Test, und die Erholung loest keinen Entkopplungshinweis aus`() {
        val ride = rpo(EngineConfig(athlete, hrPlus = HrPlusConfig(limitBpm = 90), hrPlusEnabled = true, softStartSeconds = 0))
        ride.runTo(TestPhase.COOLDOWN)
        assertTrue(ride.results.all { it.state.hrReductionW == 0 && !it.state.hrPlusActive })
        assertEquals(0, ride.events.count { it is RideEvent.DecouplingHint })
    }

    // ---- Vorlauf: Startsteigung nach Gang ----

    private val physics = PhysicsParams()

    /** RPO-Test an einem Rad, dessen Leistung ohne ERG aus Gang, Trittfrequenz (90) und Steigung folgt. */
    private inner class Bike(var gear: SimGear) {
        val ride = Ride(FtpTestProtocols.rpo(250)) {
            ergW ?: physics.climbPowerW(gear.developmentM * 90 / 60, (mode as? TrainerCommand.Slope)?.gradePct ?: 0.0).roundToInt()
        }.apply { engine.start() }
        val lead get() = ride.test.lead!!

        /** Leistung, die im Block bei Zieltrittfrequenz anliegt */
        fun powerAt(rpm: Int) = physics.climbPowerW(gear.developmentM * rpm / 60, (ride.mode as TrainerCommand.Slope).gradePct)
    }

    @Test
    fun `Vorlauf stellt die Startsteigung auf den eingelegten Gang ein, vor beiden All-outs`() {
        for (sprocket in listOf(12, 14, 16, 18, 21)) {
            val bike = Bike(SimGear(42, sprocket))
            bike.ride.runTo(TestPhase.SPRINT)
            assertEquals("42×$sprocket", 500.0, bike.powerAt(100), 25.0)
            bike.ride.runTo(TestPhase.TRIAL)
            assertEquals("42×$sprocket", 275.0, bike.powerAt(95), 14.0)
            bike.ride.run(100)
            assertEquals("im Block ändert sich nichts mehr von selbst", 275.0, bike.powerAt(95), 14.0)
        }
    }

    @Test
    fun `im Vorlauf rollt es in der Ebene, der Berg kommt mit dem ersten Zaehlschlag`() {
        val bike = Bike(SimGear(42, 16))
        val ride = bike.ride
        ride.runTo(TestPhase.LEAD_IN)
        assertEquals(GearStatus.MEASURING, bike.lead.status)
        while (ride.state.player!!.remainingInStepS!! > 6) {
            ride.second()
            assertEquals(0.0, ride.state.gradePct!!, 0.0)
        }
        assertEquals(GearStatus.FITS, bike.lead.status)
        assertEquals(4.1, bike.lead.startGradePct, 1e-9)
        assertEquals(500.0, bike.lead.expectedW!!.toDouble(), 5.0)
        assertEquals(5.51, bike.lead.developmentM!!, 0.03)

        val tick = ride.second()
        assertEquals(listOf(5), tick.events.filterIsInstance<RideEvent.Countdown>().map { it.secondsLeft })
        assertEquals(TrainerCommand.Slope(4.1), ride.mode)
        assertEquals("fürs Protokoll", listOf(4.1), tick.events.filterIsInstance<RideEvent.StartGradeSet>().map { it.lead.startGradePct })
        ride.runTo(TestPhase.SPRINT)
        assertEquals(TrainerCommand.Slope(4.1), ride.mode)
        assertNull("im All-out ist der Vorlauf vorbei", ride.test.lead)
    }

    @Test
    fun `wer im Vorlauf schaltet, bekommt die Steigung fuer den neuen Gang`() {
        val bike = Bike(SimGear(42, 32))
        bike.ride.runTo(TestPhase.LEAD_IN)
        bike.ride.run(10)
        assertEquals("Hinweis zum Schalten", GearStatus.TOO_LIGHT, bike.lead.status)
        bike.gear = SimGear(42, 14)
        bike.ride.run(5)
        assertEquals(GearStatus.FITS, bike.lead.status)
        bike.ride.runTo(TestPhase.SPRINT)
        assertEquals(TrainerCommand.Slope(2.7), bike.ride.mode)

        bike.ride.runTo(TestPhase.LEAD_IN)
        bike.gear = SimGear(42, 10)
        bike.ride.run(10)
        assertEquals("zu schwer für die zwölf Minuten", GearStatus.TOO_HEAVY, bike.lead.status)
    }

    @Test
    fun `Handkorrektur im Vorlauf gilt fuer den All-out, ab dem Einzaehlen wirkt sie sofort`() {
        val bike = Bike(SimGear(42, 16))
        val ride = bike.ride
        ride.runTo(TestPhase.LEAD_IN)
        ride.run(10)
        ride.engine.adjustGrade(0.5)
        ride.second()
        assertEquals("gerollt wird weiter in der Ebene", TrainerCommand.Slope(0.0), ride.mode)
        assertEquals(4.6, bike.lead.startGradePct, 1e-9)
        while (ride.state.player!!.remainingInStepS!! > 5) ride.second()
        assertEquals(TrainerCommand.Slope(4.6), ride.mode)
        ride.engine.adjustGrade(-0.2)
        ride.second()
        assertEquals(TrainerCommand.Slope(4.4), ride.mode)
        assertEquals("die Anzeige folgt", 4.4, bike.lead.startGradePct, 1e-9)
        ride.runTo(TestPhase.SPRINT)
        assertEquals(TrainerCommand.Slope(4.4), ride.mode)

        ride.runTo(TestPhase.TRIAL)
        assertEquals("der zweite Vorlauf beginnt ohne Korrektur", 275.0, bike.powerAt(95), 14.0)
    }

    @Test
    fun `Pause im Vorlauf - danach wird neu gemessen, die Steigung kommt trotzdem rechtzeitig`() {
        val bike = Bike(SimGear(42, 16))
        val ride = bike.ride
        ride.runTo(TestPhase.LEAD_IN)
        ride.run(8)
        ride.engine.pause()
        ride.run(20)
        ride.engine.resume()
        ride.second()
        assertEquals(TrainerCommand.Slope(0.0), ride.mode)
        assertEquals("der Gang ist nicht vergessen", GearStatus.FITS, bike.lead.status)
        ride.runTo(TestPhase.SPRINT)
        assertEquals(TrainerCommand.Slope(4.1), ride.mode)
    }

    @Test
    fun `Abbruch im Vorlauf fuehrt ins Ausfahren, die Erholung samt Vorlauf dauert 20 Minuten`() {
        val aborted = Bike(SimGear(42, 16)).ride
        aborted.runTo(TestPhase.LEAD_IN)
        aborted.run(5)
        aborted.engine.endTest()
        aborted.second()
        assertEquals(TestPhase.COOLDOWN, aborted.phase)
        assertEquals(TrainerCommand.Erg(100), aborted.mode)
        assertNull(aborted.test.lead)

        val ride = Bike(SimGear(42, 16)).ride
        ride.runTo(TestPhase.COOLDOWN)
        assertEquals(1200, (ride.test.result as RpoResult).recoveryS)
        assertEquals(emptyList<TestNote>(), ride.test.result.notes)
        assertTrue(ride.test.result.valid)
    }

    @Test
    fun `mit dem Simulator faehrt sich der ganze Test, die Leistung folgt dem Gang`() {
        val trainer = SimTrainer(seed = 4)
        trainer.gear = SimGear(42, 21)
        val ride = Ride(FtpTestProtocols.rpo(250)) {
            when (val m = mode) {
                is TrainerCommand.Erg -> trainer.targetW = m.watts.toDouble()
                is TrainerCommand.Slope -> trainer.climb(m.gradePct)
                else -> trainer.roll()
            }
            trainer.step().powerW
        }.apply { engine.start() }
        ride.runTo(TestPhase.COOLDOWN)
        val result = ride.test.result as RpoResult
        assertTrue("${result.faults} ${result.notes}", result.valid && result.notes.isEmpty())
        assertEquals("rund 500 W bei 100 rpm", 480.0, result.p1W!!, 40.0)
        assertEquals("rund 275 W bei 95 rpm", 290.0, result.p12W!!, 30.0)
    }

    // ---- Signale und Runden ----

    @Test
    fun `vor jedem Phasenwechsel zaehlen fuenf Sekunden herunter, All-outs kuendigen sich als Last an`() {
        val ride = rpo()
        while (ride.engine.status != PlayerStatus.FINISHED) ride.second()
        val changes = LinkedHashMap<TestPhase, LoadChange>()
        for ((i, r) in ride.results.withIndex()) {
            val started = r.events.filterIsInstance<RideEvent.StepStarted>().firstOrNull() ?: continue
            val phase = r.state.player!!.step!!.testPhase!!
            val before = ride.results.getOrNull(i - 1)?.state?.player?.step?.testPhase
            val counts = (5 downTo 1).map { back -> ride.results.getOrNull(i - back)?.events?.filterIsInstance<RideEvent.Countdown>()?.singleOrNull() }
            if (before == null || before == phase) {
                assertTrue(counts.filterNotNull().none { it.phaseChange })
                continue
            }
            changes[phase] = started.change
            assertEquals(listOf(5, 4, 3, 2, 1), counts.map { it!!.secondsLeft })
            for (c in counts) {
                assertTrue(c!!.phaseChange)
                assertEquals("Richtung des Einzählens wie beim Wechsel", started.change, c.change)
                val heard = CueSounds.countIn(c.change, c.secondsLeft, c.phaseChange) != null
                assertEquals("eingezählt wird der Start, nicht schon der Vorlauf", phase != TestPhase.LEAD_IN, heard)
            }
        }
        assertEquals(
            mapOf(
                TestPhase.LEAD_IN to LoadChange.SAME,
                TestPhase.SPRINT to LoadChange.UP, TestPhase.RECOVERY to LoadChange.DOWN,
                TestPhase.TRIAL to LoadChange.UP, TestPhase.COOLDOWN to LoadChange.DOWN,
            ),
            changes,
        )
        assertEquals("Halbzeit der 12 Minuten", listOf(360), ride.events.filterIsInstance<RideEvent.Halfway>().map { it.remainingS })
    }

    @Test
    fun `Rampe - jede Stufe klingt nach mehr Last, auch der Anfang unter der Einfahrleistung`() {
        val ride = ramp()
        ride.runTo(TestPhase.RAMP)
        ride.run(20 * 60)
        val started = ride.events.filterIsInstance<RideEvent.StepStarted>().drop(1)
        assertEquals(21, started.size)
        assertTrue(started.all { it.change == LoadChange.UP })
    }

    @Test
    fun `jede Phase und jede Stufe beginnt eine Runde, auch in der FIT-Datei`() {
        val ride = rpo()
        while (ride.engine.status != PlayerStatus.FINISHED) ride.second()
        assertEquals(listOf(570, 1830), ride.engine.laps.filter { it.name == "Vorlauf" }.map { it.startSampleIndex })
        val starts = ride.engine.laps.associate { it.name to it.startSampleIndex }
        assertEquals(0, starts["Einfahren"])
        assertEquals(600, starts["1 min All-out"])
        assertEquals(660, starts["Aktive Erholung"])
        assertEquals(1860, starts["12 min Zeitfahren"])
        assertEquals(2580, starts["Ausfahren"])

        val file = temp.newFile("test.fit")
        FitExporter.write(file, ride.engine.export())
        val laps = DecodedFit(file).laps
        assertEquals(ride.engine.laps.size, laps.size)
        assertEquals("Leistung der Minute steht als Rundenschnitt in der Datei", 583, laps[9].avgPower)
        assertEquals(335, laps[12].avgPower)
        assertEquals(60f, laps[9].totalTimerTime, 0.01f)
        assertEquals(720f, laps[12].totalTimerTime, 0.01f)

        val steps = ramp()
        steps.runTo(TestPhase.RAMP)
        steps.run(150)
        steps.engine.endTest()
        steps.second()
        assertEquals(listOf("Einfahren", "Stufe 1 · 100 W", "Stufe 2 · 120 W", "Stufe 3 · 140 W", "Ausfahren"), steps.engine.laps.map { it.name })
    }
}
