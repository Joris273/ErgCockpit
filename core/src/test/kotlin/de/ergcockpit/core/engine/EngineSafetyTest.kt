package de.ergcockpit.core.engine

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.protocol.HeartRateMeasurement
import de.ergcockpit.core.workout.PlayerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schutzregeln der Engine aus der Abnahme (Befunde H2, M4, M7, M9, N4, N5). */
class EngineSafetyTest {

    private val athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185)
    private var nowMs = 1_797_000_000_000L

    private fun workout(vararg steps: WorkoutStep) =
        Workout(id = "safety", name = "Schutz", source = WorkoutSource.FILE_ZWO, steps = steps.toList())

    private fun engine(vararg steps: WorkoutStep) =
        RideEngine(workout(*steps), EngineConfig(athlete = athlete, softStartSeconds = 0))

    private fun RideEngine.second(powerW: Int? = 150, bpm: Int? = 130): TickResult {
        nowMs += 1000
        onTrainerData(TrainerData(nowMs, powerW, 90.0, null))
        if (bpm != null) onHeartRate(HeartPacket(nowMs, HeartRateMeasurement(bpm, true, null, listOf(60_000.0 / bpm))))
        return tick(nowMs)
    }

    @Test
    fun `ERG-Soll wird auf die Sicherheitsgrenze begrenzt und einmal gemeldet (Befund H2)`() {
        val e = engine(WorkoutStep("Tippfehler", 120, PowerSpec.PercentFtp(1000.0), kind = StepKind.STEADY))
        e.start()
        val results = (1..30).map { e.second() }
        val cap = SafetyLimits().targetCapW(athlete.ftpW)
        assertEquals(750, cap) // 3 × FTP liegt unter 1500 W
        val commands = results.mapNotNull { it.targetCommandW }
        assertTrue(commands.isNotEmpty())
        assertTrue("nie über der Grenze: $commands", commands.all { it <= cap })
        assertEquals(cap, results.last().state.targetW)
        val capped = results.flatMap { it.events }.filterIsInstance<RideEvent.TargetCapped>()
        assertEquals(listOf(RideEvent.TargetCapped(2500, cap)), capped)
    }

    @Test
    fun `ohne FTP gilt die absolute Grenze`() {
        assertEquals(1500, SafetyLimits().targetCapW(0))
        assertEquals(450, SafetyLimits().targetCapW(150))
    }

    @Test
    fun `Leistung als NaN fuehrt nicht zu einer Ausnahme (Befund N5)`() {
        val e = engine(WorkoutStep("kaputt", 120, PowerSpec.Watts(Double.NaN), kind = StepKind.STEADY))
        e.start()
        val results = (1..10).map { e.second() }
        assertTrue(results.mapNotNull { it.targetCommandW }.all { it == 0 })
        assertNull(results.last().state.baseTargetW)
    }

    @Test
    fun `unplausible Trainerwerte werden verworfen und gemeldet (Befund M4)`() {
        val e = engine(WorkoutStep("Grundlage", 600, PowerSpec.Watts(150.0), kind = StepKind.STEADY))
        e.start()
        nowMs += 1000
        e.onTrainerData(TrainerData(nowMs, 65_000, Double.NaN, -3.0))
        val first = e.tick(nowMs)
        assertNull(first.state.powerW)
        assertNull(first.state.cadenceRpm)
        assertEquals(1, e.implausibleTrainerValues)
        val events = (1..70).flatMap { e.second().events }.filterIsInstance<RideEvent.ImplausibleTrainerData>()
        assertEquals(listOf(RideEvent.ImplausibleTrainerData(1)), events)
        assertEquals("Leistungsschnitt ohne den Messfehler", 150.0, e.currentState().avgPowerW!!, 1e-9)
    }

    @Test
    fun `doppelte HF-Pakete und unbrauchbare R-R-Werte werden verworfen (Befunde M7, N4)`() {
        val e = engine(WorkoutStep("Grundlage", 600, PowerSpec.Watts(150.0), kind = StepKind.STEADY))
        e.start()
        nowMs += 1000
        val m = HeartRateMeasurement(120, true, null, listOf(500.0, 500.0))
        e.onHeartRate(HeartPacket(nowMs, m))
        e.onHeartRate(HeartPacket(nowMs + 20, m)) // zweite Verbindung, gleicher Inhalt
        e.onHeartRate(HeartPacket(nowMs + 600, m.copy(rrMs = listOf(Double.NaN, -5.0, 480.0))))
        val r = e.tick(nowMs + 600)
        assertEquals(1, e.duplicateHeartPackets)
        assertEquals(2, e.invalidRrValues)
        assertEquals(listOf(500.0, 500.0, 480.0), r.newBeats.map { it.rrMs })
    }

    @Test
    fun `M1 echtes Folgepaket mit gleichem Inhalt nach BLE-Buendelung bleibt erhalten`() {
        val e = engine(WorkoutStep("Grundlage", 600, PowerSpec.Watts(150.0), kind = StepKind.STEADY))
        e.start()
        nowMs += 1000
        val m = HeartRateMeasurement(100, true, null, listOf(600.0))
        e.onHeartRate(HeartPacket(nowMs, m))
        e.onHeartRate(HeartPacket(nowMs + 250, m)) // nächster Schlag, gleiches Intervall, gebündelt zugestellt
        val r = e.tick(nowMs + 250)
        assertEquals(0, e.duplicateHeartPackets)
        assertEquals(listOf(600.0, 600.0), r.newBeats.map { it.rrMs })
    }

    @Test
    fun `ohne frische HF bleibt die Anzeige leer (Befund M6)`() {
        val e = engine(WorkoutStep("Grundlage", 600, PowerSpec.Watts(150.0), kind = StepKind.STEADY))
        e.start()
        repeat(30) { e.second() }
        assertEquals(130, e.currentState().heartRate)
        val after = (1..10).map { e.second(bpm = null).state }
        assertNull("Gurt weg: keine alte HF stehen lassen", after.last().heartRate)
        assertTrue(!after.last().heartFresh)
    }

    @Test
    fun `nach Pause und Weiterspringen wird das Soll wieder gesendet (Befund M9)`() {
        val e = engine(
            WorkoutStep("eins", 120, PowerSpec.Watts(150.0), kind = StepKind.STEADY),
            WorkoutStep("zwei", 120, PowerSpec.Watts(150.0), kind = StepKind.STEADY),
        )
        e.start()
        repeat(10) { e.second() }
        e.pause()
        val paused = (1..5).map { e.second() }
        assertEquals(PlayerStatus.PAUSED, paused.last().state.status)
        assertTrue(paused.all { it.targetCommandW == null })
        e.skipForward()
        assertEquals("Anzeige zeigt das Soll des neuen Abschnitts", 150, e.second().state.targetW)
        e.resume()
        val resumed = (1..3).mapNotNull { e.second().targetCommandW }
        assertEquals("gleiches Soll wie vor der Pause wird trotzdem erneut gesendet", 150, resumed.first())
    }
}
