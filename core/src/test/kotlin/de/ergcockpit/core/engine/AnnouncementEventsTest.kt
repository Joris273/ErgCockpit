package de.ergcockpit.core.engine

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.sim.SimTrainer
import de.ergcockpit.core.sound.Announcements
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sprachansagen bei langen Abschnitten und bei einer Serie kurzer Intervalle (30/15). */
class AnnouncementEventsTest {

    private val athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185)

    /** Fährt das Workout in virtueller Zeit und liefert (Sekunde, Ansagetext) für jede Ansage. */
    private fun spoken(workout: Workout): List<Pair<Int, String>> {
        val engine = RideEngine(workout, EngineConfig(athlete = athlete, softStartSeconds = 0))
        val trainer = SimTrainer(3)
        var now = 1_797_000_000_000L
        val out = ArrayList<Pair<Int, String>>()
        engine.start()
        var second = 0
        while (engine.status != de.ergcockpit.core.workout.PlayerStatus.FINISHED && second < 10_000) {
            now += 1000
            second++
            val t = trainer.step()
            engine.onTrainerData(TrainerData(now, t.powerW, t.cadenceRpm, null))
            val result = engine.tick(now)
            result.targetCommandW?.let { trainer.targetW = it.toDouble() }
            for (e in result.events) Announcements.forEvent(e)?.let { out += second to it }
        }
        return out
    }

    @Test
    fun `30-15-Serie wird einmal angesagt und dann nur mitgezaehlt`() {
        val steps = ArrayList<WorkoutStep>()
        steps += WorkoutStep("Einfahren", 300, PowerSpec.Watts(150.0), kind = StepKind.WARMUP)
        repeat(8) {
            steps += WorkoutStep("30 s", 30, PowerSpec.Watts(330.0), kind = StepKind.WORK)
            steps += WorkoutStep("15 s", 15, PowerSpec.Watts(120.0), kind = StepKind.RECOVERY)
        }
        steps += WorkoutStep("Ausfahren", 300, PowerSpec.Watts(140.0), kind = StepKind.COOLDOWN)
        val said = spoken(Workout("s", "30/15", steps = steps, source = WorkoutSource.FILE_ZWO))
        val texts = said.map { it.second }

        assertTrue(texts.toString(), texts.contains("Gleich: 8 mal 30 Sekunden, 330 Watt. Pause 15 Sekunden bei 120 Watt."))
        assertEquals(listOf("Los!", "Zwei", "Drei", "Vier", "Fünf", "Sechs", "Sieben", "Letzte!"),
            texts.filter { it == "Los!" || it == "Letzte!" || it in setOf("Zwei", "Drei", "Vier", "Fünf", "Sechs", "Sieben") })
        // in der Serie keine Einzelansagen der 30-s- und 15-s-Abschnitte
        assertTrue(texts.none { it.startsWith("Gleich Erholung: 15") || it.startsWith("Gleich geht's los: 30") })
        assertTrue(texts.contains("Serie geschafft!"))
        assertTrue(texts.last() == "Training beendet. Stark gefahren!")
        // die Serienansage kommt 10 s vor dem Ende des Einfahrens
        assertEquals(290, said.first { it.second.startsWith("Gleich: 8 mal") }.first)
    }

    @Test
    fun `lange Intervalle werden einzeln mit Nummer angesagt, Halbzeit in harten Abschnitten`() {
        val steps = ArrayList<WorkoutStep>()
        steps += WorkoutStep("Einfahren", 120, PowerSpec.Watts(150.0), kind = StepKind.WARMUP)
        repeat(3) {
            steps += WorkoutStep("Schwelle", 240, PowerSpec.Watts(260.0), kind = StepKind.WORK)
            steps += WorkoutStep("Erholung", 120, PowerSpec.Watts(130.0), kind = StepKind.RECOVERY)
        }
        val texts = spoken(Workout("l", "3x4", steps = steps, source = WorkoutSource.FILE_ZWO)).map { it.second }
        assertTrue(texts.toString(), texts.contains("Gleich Intervall 1 von 3: 4 Minuten, 260 Watt."))
        assertTrue(texts.contains("Gleich Intervall 3 von 3: 4 Minuten, 260 Watt."))
        assertTrue(texts.contains("Gleich Erholung: 2 Minuten, 130 Watt."))
        assertEquals(3, texts.count { it == "Halbzeit!" })
        // das letzte Erholungsstück endet das Workout
        assertTrue(texts.contains("Noch zehn Sekunden – gleich geschafft!"))
        // lange Serie: kein Mitzählen
        assertTrue(texts.none { it == "Los!" || it == "Zwei" })
    }
}
