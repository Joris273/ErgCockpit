package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import org.junit.Test
import java.time.LocalDate

/** Gleichheit der reinen Helfer aus `intervals_api.py` (Profil, Athletenwerte, Kurven, Fehler). */
class IcuApiParsingGoldenTest {

    @Test
    fun `reine Helfer aus intervals_api sind gleich zur Python-Fassung`() {
        val cases = Golden.load("api_cases.json") as List<*>
        for (raw in cases) {
            val case = Dyn.obj(raw)!!
            val name = case["name"] as String
            val input = Dyn.obj(Golden.revive(case["input"]))!!
            val actual: Any? = when (case["fn"] as String) {
                "parse_athlete_settings" -> IcuApiParsing.parseAthleteSettings(
                    Dyn.obj(input["athlete"]), LocalDate.of(2026, 12, 15),
                )
                "build_profile" -> IcuApiParsing.buildProfile(
                    Dyn.obj(input["conf"]), Dyn.obj(input["thresholds"]),
                    Dyn.obj(input["body"]), Dyn.obj(input["athlete"]),
                )
                "power_curve_from_response" -> IcuApiParsing.powerCurveFromResponse(input["response"])
                "is_permanent_absence" -> IcuApiParsing.isPermanentAbsence(errorOf(input))
                "parse_pace_to_speed" -> IcuApiParsing.parsePaceToSpeed(input["text"])
                "age_from_birthdate" -> IcuApiParsing.ageFromBirthdate(
                    input["birthdate"], LocalDate.parse(input["today"] as String),
                )
                else -> throw AssertionError("Unbekannte Funktion bei $name")
            }
            Golden.assertSameValue(name, case["expected"], actual)
        }
    }

    /** Baut den Fehler, den der Python-Fall beschreibt. */
    private fun errorOf(input: Obj): Throwable? = when (input["kind"]) {
        "none" -> null
        "api" -> IcuApiError("x", (input["status"] as? Number)?.toInt())
        else -> RuntimeException("netz")
    }
}
