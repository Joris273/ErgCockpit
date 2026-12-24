package de.ergcockpit.ui

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.engine.EngineConfig
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.RideState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Texte der Zeitkarte und Bemerkungen im Cockpit, aus dem echten Zustand der Engine. */
class CockpitTextTest {

    private val steps = listOf(
        WorkoutStep("Einrollen", 60, PowerSpec.PercentFtp(50.0), text = "Einrollen", section = "Warmup"),
        WorkoutStep("Schwelle 1/2", 120, PowerSpec.PercentFtp(100.0), text = "Schwelle", section = "Main Set", cadenceLow = 90, cadenceHigh = 90),
        WorkoutStep(
            "Ruhig atmen und die Schultern lo", 60, PowerSpec.PercentFtp(60.0), PowerSpec.PercentFtp(40.0),
            text = "Ruhig atmen und die Schultern locker lassen, danach trinken", section = "Main Set",
        ),
        WorkoutStep("Freie Fahrt", 60, null),
    )
    private val workout = Workout("t", "Test", "Schwelle entwickeln", steps, WorkoutSource.INTERVALS_ICU)
    private val engine = RideEngine(workout, EngineConfig(AthleteProfile(ftpW = 250), softStartSeconds = 0))
    private var now = 1_797_000_000_000L

    private fun run(seconds: Int): RideState {
        repeat(seconds) {
            now += 1000
            engine.tick(now)
        }
        return engine.currentState()
    }

    private fun lines(state: RideState) = timeView(state).cardLines.map { (it.label + " " + it.value).trim() }
    private fun flat(state: RideState) = timeView(state).flatLines.map { (it.label + " " + it.value).trim() }

    @Test
    fun `Watt unter der Restzeit folgen der Leistungskorrektur, im laufenden und im naechsten Abschnitt`() {
        engine.start()
        assertEquals(listOf("125 W", "danach Schwelle 1/2", "250 W · 90 rpm · 2:00"), lines(run(5)))
        engine.adjustBiasPercent(5.0)
        engine.adjustBiasPercent(1.0)
        assertEquals(listOf("133 W", "danach Schwelle 1/2", "265 W · 90 rpm · 2:00"), lines(run(1)))
        assertEquals(listOf("133 W", "→ 265 W · 90 rpm · 2:00"), flat(engine.currentState()))
        engine.adjustBiasWatts(-10.0)
        // die Korrektur bleibt über den Wechsel hinaus gültig; die Rampe danach wird an beiden Enden mitgerechnet
        assertEquals(listOf("255 W · 90 rpm", "danach Ruhig atmen und die Schultern lo", "149 → 96 W · 1:00"), lines(run(60)))
        engine.resetBias()
        assertEquals("250 W · 90 rpm", lines(run(1)).first())
    }

    @Test
    fun `Anzeige nennt dieselben Watt wie die Ansage`() {
        engine.adjustBiasPercent(-5.0)
        engine.start()
        run(1)
        engine.adjustBiasPercent(-1.0)
        var announced: RideEvent.Upcoming? = null
        repeat(55) {
            now += 1000
            engine.tick(now).events.filterIsInstance<RideEvent.Upcoming>().firstOrNull()?.let { announced = it }
        }
        assertEquals(235, announced!!.next!!.startW)
        assertEquals("235 W · 90 rpm · 2:00", lines(engine.currentState()).last())
    }

    @Test
    fun `freie Fahrt und letzter Abschnitt`() {
        engine.start()
        run(1)
        engine.jumpTo(2)
        assertEquals(listOf("150 → 100 W", "danach Freie Fahrt", "freie Fahrt · 1:00"), lines(run(1)))
        engine.skipForward()
        assertEquals(listOf("freie Fahrt", "letzter Schritt"), lines(run(1)))
    }

    @Test
    fun `keine Einblendung fuer das, was als Naechstes kommt, und keine Wiederholung des Namens`() {
        run(1)
        assertEquals("vor dem Start das Ziel", "Schwelle entwickeln", cockpitNote(workout, engine.currentState(), pinned = false, dismissedAtStep = -1)!!.text)
        assertNull("weggetippt", cockpitNote(workout, engine.currentState(), pinned = false, dismissedAtStep = 0))
        engine.start()
        // zwei Abschnitte lang nichts: Bemerkung = Name, und vor dem Wechsel kommt auch nichts mehr
        repeat(178) { second ->
            assertNull("Sekunde $second", cockpitNote(workout, run(1), pinned = false, dismissedAtStep = -1))
        }
    }

    @Test
    fun `eine Bemerkung, die mehr sagt als der Name, erscheint zu Beginn des Abschnitts`() {
        engine.start()
        run(1)
        engine.jumpTo(2)
        val note = cockpitNote(workout, run(1), pinned = false, dismissedAtStep = -1)
        assertEquals(CockpitNote("Main Set", "Ruhig atmen und die Schultern locker lassen, danach trinken"), note)
        assertNull("weggetippt", cockpitNote(workout, engine.currentState(), pinned = false, dismissedAtStep = 2))
        assertNull("nach 15 s verschwindet sie", cockpitNote(workout, run(15), pinned = false, dismissedAtStep = -1))
    }

    @Test
    fun `Antippen der Zeitkarte zeigt Bemerkung und Ziel jederzeit`() {
        engine.start()
        val note = cockpitNote(workout, run(30), pinned = true, dismissedAtStep = -1)
        assertEquals(CockpitNote("Warmup", "Einrollen", "Schwelle entwickeln"), note)
        engine.jumpTo(3)
        assertNotNull(cockpitNote(workout, run(30), pinned = true, dismissedAtStep = -1))
    }
}
