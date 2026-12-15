package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.AthleteProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Bemerkungen und Abschnitte der Intervalle aus einem Intervals.icu-Kalendereintrag. */
class IcuWorkoutNotesTest {

    private val athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185)

    /**
     * Aufbau wie von Intervals.icu geliefert: Der Kalendereintrag trägt den ganzen Workout-Text, das
     * `workout_doc` nur die Zielbeschreibung. Wiederholungen kennen ihre Überschrift, einfache Abschnitte
     * nicht, und die Bemerkung einer Zeile mit Zonenangabe („Aktive Pause Z2“) fehlt im Dokument.
     */
    private fun event(description: String) = Json.parseToJsonElement(
        """
        {
          "id": 7, "category": "WORKOUT", "type": "Ride", "name": "Over-Unders",
          "description": ${JsonPrimitive(description)},
          "start_date_local": "2026-12-15T00:00:00",
          "workout_doc": {
            "description": "Ziel: Kurzer Reiz ohne Ermüdung.",
            "steps": [
              {"duration": 600, "warmup": true, "ramp": true, "power": {"start": 45, "end": 65, "units": "%ftp"}, "text": "Lockeres Einrollen"},
              {"reps": 2, "text": "Over-Under Serie 1 2x", "steps": [
                 {"duration": 120, "power": {"value": 90, "units": "%ftp"}, "text": "Under Laktat verwerten"},
                 {"duration": 60, "power": {"value": 104, "units": "%ftp"}, "text": "Over sanft antesten"}
              ]},
              {"duration": 300, "power": {"value": 55, "units": "%ftp"}},
              {"duration": 600, "cooldown": true, "ramp": true, "power": {"start": 62, "end": 40, "units": "%ftp"}, "text": "Ruhiges Ausfahren"}
            ]
          }
        }
        """.trimIndent(),
    ).jsonObject

    private val script = """
        Ziel: Kurzer Reiz ohne Ermüdung.

        Warmup
        - Lockeres Einrollen 10m ramp 45%-65% 90rpm

        Over-Under Serie 1 2x
        - Under Laktat verwerten 2m 90% 90rpm
        - Over sanft antesten 1m 104% 95rpm

        Zwischenpause
        - Aktive Pause Z2 5m 55% 85rpm

        Cooldown
        - Ruhiges Ausfahren 10m ramp 62%-40% 85rpm
    """.trimIndent()

    @Test
    fun `Bemerkung, Abschnitt und Zielbeschreibung werden uebernommen`() {
        val w = IcuWorkoutParser.parseEvent(event(script), athlete)!!
        assertEquals("nur das Ziel, nicht der ganze Workout-Text", "Ziel: Kurzer Reiz ohne Ermüdung.", w.description)
        assertEquals(
            listOf(
                "Lockeres Einrollen", "Under Laktat verwerten 1/2", "Over sanft antesten 1/2",
                "Under Laktat verwerten 2/2", "Over sanft antesten 2/2", "Aktive Pause Z2", "Ruhiges Ausfahren",
            ),
            w.steps.map { it.name },
        )
        assertEquals(
            listOf("Warmup", "Over-Under Serie 1", "Over-Under Serie 1", "Over-Under Serie 1", "Over-Under Serie 1", "Zwischenpause", "Cooldown"),
            w.steps.map { it.section },
        )
        // Die im Dokument fehlende Bemerkung kommt aus dem Workout-Text
        assertEquals("Aktive Pause Z2", w.steps[5].text)
        assertEquals("Under Laktat verwerten", w.steps[1].text)
    }

    @Test
    fun `passt der Workout-Text nicht zum Dokument, wird ihm nichts entnommen`() {
        // eine Schrittzeile zu viel
        val extra = IcuWorkoutParser.parseEvent(event("$script\n- Zusatz 5m 50%"), athlete)!!
        assertNull(extra.steps[5].text)
        assertNull(extra.steps[0].section)
        assertEquals("die Überschrift der Wiederholung steht im Dokument selbst", "Over-Under Serie 1", extra.steps[1].section)
        // gleiche Zeilenzahl, aber andere Bemerkung als im Dokument
        val changed = IcuWorkoutParser.parseEvent(event(script.replace("Lockeres Einrollen", "Ganz anders")), athlete)!!
        assertEquals("Lockeres Einrollen", changed.steps[0].text)
        assertNull(changed.steps[5].text)
        // ohne Workout-Text
        val none = IcuWorkoutParser.parseEvent(event(""), athlete)!!
        assertNull(none.steps[5].text)
        assertEquals(7, none.steps.size)
    }

    @Test
    fun `Schrittzeilen des Workout-Texts - Bemerkung endet vor der ersten Zielangabe`() {
        val hints = IcuWorkoutParser.descriptionHints(
            """
            Einleitung ohne Bezug

            Main Set 3x
            - Kurzer K3 Motorik-Impuls 4m 84% 65rpm
            - 3m 50%

            - Freies Rollen freeride 5m
            Schluss
            - Ausfahren 29m ramp 62%-40% 85rpm
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                IcuWorkoutParser.StepHint("Kurzer K3 Motorik-Impuls", "Main Set"),
                IcuWorkoutParser.StepHint(null, "Main Set"),
                IcuWorkoutParser.StepHint("Freies Rollen", null),
                IcuWorkoutParser.StepHint("Ausfahren", "Schluss"),
            ),
            hints,
        )
    }
}
