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

        assertTrue(texts.toString(), texts.contains("Gleich 8 Intervalle: 30 Sekunden, 330 Watt. Pause: 15 Sekunden, 120 Watt."))
        assertEquals(listOf("Los!", "Zwei", "Drei", "Vier", "Fünf", "Sechs", "Sieben", "Letzte!"),
            texts.filter { it == "Los!" || it == "Letzte!" || it in setOf("Zwei", "Drei", "Vier", "Fünf", "Sechs", "Sieben") })
        // in der Serie keine Einzelansagen der 30-s- und 15-s-Abschnitte
        assertTrue(texts.none { it.startsWith("Gleich Erholung: 15") || it.startsWith("Gleich geht's los: 30") })
        assertTrue(texts.contains("Serie geschafft!"))
        assertTrue(texts.last() == "Training beendet. Stark gefahren!")
        // die Serienansage kommt 10 s vor dem Ende des Einfahrens
        assertEquals(290, said.first { it.second.startsWith("Gleich 8 Intervalle:") }.first)
    }

    /** Serie aus [reps] kurzen Intervallen samt Pausen */
    private fun series(reps: Int, workS: Int, workW: Double, restS: Int, restW: Double) = (1..reps).flatMap {
        listOf(
            WorkoutStep("Intervall", workS, PowerSpec.Watts(workW), kind = StepKind.WORK),
            WorkoutStep("Pause", restS, PowerSpec.Watts(restW), kind = StepKind.RECOVERY),
        )
    }

    private fun texts(vararg steps: List<WorkoutStep>) = spoken(Workout("t", "Test", steps = steps.toList().flatten(), source = WorkoutSource.FILE_ZWO)).map { it.second }

    private fun one(seconds: Int, watts: Double, kind: StepKind) = listOf(WorkoutStep("x", seconds, PowerSpec.Watts(watts), kind = kind))

    @Test
    fun `aus einer kurzen Pause heraus wird der lange harte Abschnitt angesagt`() {
        val said = texts(one(300, 200.0, StepKind.STEADY), one(15, 100.0, StepKind.RECOVERY), one(240, 280.0, StepKind.WORK), one(300, 130.0, StepKind.COOLDOWN))
        assertTrue(said.toString(), "Gleich geht's los: 4 Minuten, 280 Watt." in said)
    }

    @Test
    fun `eine zweite Serie direkt nach der ersten wird angesagt`() {
        val said = texts(one(300, 150.0, StepKind.WARMUP), series(4, 30, 330.0, 15, 120.0), series(3, 40, 300.0, 20, 120.0), one(300, 130.0, StepKind.COOLDOWN))
        assertTrue(said.toString(), "Gleich 4 Intervalle: 30 Sekunden, 330 Watt. Pause: 15 Sekunden, 120 Watt." in said)
        assertTrue(said.toString(), "Gleich 3 Intervalle: 40 Sekunden, 300 Watt. Pause: 20 Sekunden, 120 Watt." in said)
    }

    @Test
    fun `nach der letzten kurzen Pause einer Serie kein Gerede vor dem lockeren Abschnitt`() {
        // 145 → 160 W ist ein Lastwechsel nach oben, aber kein Intervall: „Serie geschafft!“ genügt
        val said = texts(one(300, 150.0, StepKind.WARMUP), series(4, 30, 330.0, 15, 145.0), one(300, 160.0, StepKind.STEADY), series(4, 30, 330.0, 15, 145.0), one(300, 130.0, StepKind.COOLDOWN))
        assertTrue(said.toString(), said.none { it.startsWith("Gleich geht's los") || it.startsWith("Gleich Erholung") })
        assertEquals(2, said.count { it == "Serie geschafft!" })
        assertEquals(2, said.count { it.startsWith("Gleich 4 Intervalle") })
    }

    @Test
    fun `in Sprints und kurzen Rampenstufen bleibt die Stimme still`() {
        val sprint = texts(one(300, 170.0, StepKind.STEADY), one(12, 600.0, StepKind.WORK), one(300, 160.0, StepKind.STEADY), one(300, 130.0, StepKind.COOLDOWN))
        assertTrue(sprint.toString(), "Gleich geht's los: 12 Sekunden, 600 Watt." in sprint)
        assertTrue(sprint.toString(), sprint.none { "160 Watt" in it })

        val stairs = texts(one(300, 150.0, StepKind.WARMUP), (0..11).flatMap { one(15, 200.0 + 12 * it, StepKind.STEADY) }, one(300, 130.0, StepKind.COOLDOWN))
        assertEquals(stairs.toString(), 1, stairs.count { it.startsWith("Gleich geht's los") || it.startsWith("Weiter") })
    }

    @Test
    fun `nach einer Pause kommt eine unterbrochene Ansage noch einmal, im Einzaehlen nicht mehr`() {
        fun ride(pauseAt: Int): List<Pair<Int, Int>> {
            val steps = one(120, 150.0, StepKind.WARMUP) + one(240, 280.0, StepKind.WORK)
            val engine = RideEngine(Workout("p", "Pause", steps = steps, source = WorkoutSource.FILE_ZWO), EngineConfig(athlete = athlete, softStartSeconds = 0))
            val out = ArrayList<Pair<Int, Int>>()
            var now = 1_797_000_000_000L
            engine.start()
            repeat(125) { second ->
                if (second == pauseAt) {
                    engine.pause()
                    repeat(40) { now += 1000; engine.tick(now).events.filterIsInstance<RideEvent.Upcoming>().forEach { out += -1 to it.secondsLeft } }
                    engine.resume()
                }
                now += 1000
                engine.tick(now).events.filterIsInstance<RideEvent.Upcoming>().forEach { out += second + 1 to it.secondsLeft }
            }
            return out
        }
        assertEquals("ohne Einfluss vor der Ansage", listOf(110 to 10), ride(pauseAt = 60))
        assertEquals("zwei Sekunden nach dem Beginn der Ansage", listOf(110 to 10, 113 to 7), ride(pauseAt = 112))
        assertEquals("zu spät für eine Wiederholung", listOf(110 to 10), ride(pauseAt = 116))
    }

    @Test
    fun `Kraftausdauer - Trittfrequenzwechsel wird angesagt, Halbzeit auch unter der Haerte-Schwelle`() {
        val steps = ArrayList<WorkoutStep>()
        steps += WorkoutStep("Einfahren", 300, PowerSpec.Watts(150.0), kind = StepKind.WARMUP, cadenceLow = 90, cadenceHigh = 90)
        repeat(3) {
            // 200 W = 80 % FTP: unter HARD_FRACTION und ohne Art WORK – nur die Serie macht es zum Intervall
            steps += WorkoutStep("K3", 240, PowerSpec.Watts(200.0), cadenceLow = 65, cadenceHigh = 65)
            steps += WorkoutStep("Pause", 180, PowerSpec.Watts(120.0), kind = StepKind.RECOVERY, cadenceLow = 85, cadenceHigh = 85)
        }
        steps += WorkoutStep("Ausfahren", 300, PowerSpec.Watts(130.0), kind = StepKind.COOLDOWN, cadenceLow = 87, cadenceHigh = 87)
        val texts = spoken(Workout("k3", "K3", steps = steps, source = WorkoutSource.FILE_ZWO)).map { it.second }
        assertTrue(texts.toString(), texts.contains("Gleich Intervall 1 von 3: 4 Minuten, 200 Watt, Trittfrequenz 65."))
        assertTrue(texts.contains("Gleich Erholung: 3 Minuten, 120 Watt, Trittfrequenz 85."))
        // 85 → 87 rpm ist keine spürbare Änderung
        assertTrue(texts.contains("Gleich Ausfahren: 5 Minuten, 130 Watt."))
        assertEquals(3, texts.count { it == "Halbzeit!" })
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
