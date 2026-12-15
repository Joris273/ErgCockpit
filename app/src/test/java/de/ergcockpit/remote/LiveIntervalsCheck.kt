package de.ergcockpit.remote

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.workout.IcuWorkoutParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Gegenprobe am echten Intervals.icu-Konto, ausschließlich lesend (Profil und Kalender).
 * Läuft nur, wenn die Umgebungsvariable `INTERVALS_API_KEY` gesetzt ist; sonst wird der Test
 * übersprungen. Der Schlüssel wird nirgends gespeichert, die Ausgabe nennt keine Messwerte.
 *
 * ```
 * $env:INTERVALS_API_KEY = "…"
 * .\gradlew.bat :app:testDebugUnitTest --tests "*LiveIntervalsCheck*" -i
 * ```
 */
class LiveIntervalsCheck {

    @Test
    fun `Profil und Kalender des echten Kontos sind lesbar`() = runBlocking {
        val key = System.getenv("INTERVALS_API_KEY")
        assumeTrue("INTERVALS_API_KEY nicht gesetzt", !key.isNullOrBlank())
        val api = IntervalsApi(HttpRunner(HttpRunner.defaultClient("ErgCockpit/Test")), { "https://intervals.icu" }, { key })

        val profile = api.profile()
        println("Profil: FTP vorhanden=${profile.ftpW != null}, Indoor-FTP=${profile.indoorFtpW != null}, LTHR=${profile.lthr != null}, " +
            "Gewicht=${profile.weightKg != null}, HF-Zonen=${profile.hrZonesBpm.size}, Leistungszonen=${profile.powerZonesPct.size}")
        assertTrue("Profil ohne FTP", profile.ftpW != null || profile.indoorFtpW != null)

        val athlete = AthleteProfile(ftpW = profile.indoorFtpW ?: profile.ftpW ?: 250, lthr = profile.lthr ?: 165, maxHr = profile.maxHr ?: 185)
        val today = LocalDate.now()
        val events = api.plannedWorkouts(today.minusDays(2), today.plusDays(14))
        var parsed = 0
        for (event in events) {
            val workout = try {
                IcuWorkoutParser.parseEvent(event, athlete)
            } catch (e: Exception) {
                println("  nicht lesbar: ${e.message}")
                null
            }
            if (workout != null) {
                parsed++
                val stats = workout.stats(athlete.ftpW)
                println("  ${workout.plannedDate}: ${workout.steps.size} Schritte, ${stats.durationS / 60} min, " +
                    "Ziele vorhanden=${workout.steps.count { it.start != null }}/${workout.steps.size}")
            }
        }
        println("Kalender: ${events.size} Rad-Einträge, davon $parsed als strukturiertes Workout gelesen")
    }
}
