package de.ergcockpit.remote

import android.net.Uri
import de.ergcockpit.core.workout.IcuWorkoutParser
import de.ergcockpit.data.AppLog
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.WorkoutRepository
import kotlinx.coroutines.delay
import java.io.IOException
import java.security.SecureRandom
import java.time.LocalDate

/** Abgleich mit Intervals.icu (Profil, Kalender) und die Strava-Anmeldung. */
class CloudSync(
    private val intervals: IntervalsApi,
    private val strava: StravaApi,
    private val secrets: Secrets,
    private val settings: SettingsStore,
    private val workouts: WorkoutRepository,
    private val log: AppLog,
) {
    /** Übernimmt FTP (Indoor-FTP, falls gepflegt), Schwellen, Gewicht und Zonen aus dem Profil. */
    suspend fun syncProfile(): IcuProfile {
        val p = intervals.profile()
        settings.update { s ->
            s.copy(
                ftpW = p.indoorFtpW ?: p.ftpW ?: s.ftpW,
                lthr = p.lthr ?: s.lthr,
                maxHr = p.maxHr ?: s.maxHr,
                restingHr = p.restingHr ?: s.restingHr,
                weightKg = p.weightKg ?: s.weightKg,
                hrZonesBpm = p.hrZonesBpm.ifEmpty { s.hrZonesBpm },
                powerZonesPct = p.powerZonesPct.ifEmpty { s.powerZonesPct },
                sweetSpotMinPct = p.sweetSpotMinPct ?: s.sweetSpotMinPct,
                sweetSpotMaxPct = p.sweetSpotMaxPct ?: s.sweetSpotMaxPct,
                intervalsAthleteName = p.name,
                profileSyncedMs = System.currentTimeMillis(),
            )
        }
        log.info(TAG, "Profil von Intervals.icu übernommen")
        return p
    }

    /**
     * Holt die geplanten Rad-Workouts von vor zwei Tagen bis in 14 Tagen.
     * @return Anzahl der übernommenen Workouts
     */
    suspend fun syncCalendar(today: LocalDate = LocalDate.now()): Int {
        val athlete = settings.settings.value.athlete()
        val events = intervals.plannedWorkouts(today.minusDays(2), today.plusDays(14))
        val parsed = events.mapNotNull { event ->
            try {
                IcuWorkoutParser.parseEvent(event, athlete)
            } catch (e: Exception) {
                log.warn(TAG, "Workout „${event.text("name")}“ nicht lesbar: ${e.message}")
                null
            }
        }
        workouts.replaceCalendar(parsed)
        log.info(TAG, "Kalender: ${parsed.size} von ${events.size} Einträgen übernommen")
        return parsed.size
    }

    /** Adresse der Strava-Anmeldung; der mitgegebene Zufallswert wird bei der Rückkehr geprüft. */
    fun stravaLoginUrl(): String {
        val state = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        secrets.put(KEY_OAUTH_STATE, state)
        return strava.authorizeUrl(STRAVA_REDIRECT, state)
    }

    fun isStravaRedirect(uri: Uri): Boolean = uri.scheme == "ergcockpit" && uri.host == "localhost" && uri.path == "/strava"

    /**
     * Verarbeitet die Rückleitung von Strava.
     * @return Name des verbundenen Athleten
     */
    suspend fun completeStravaLogin(uri: Uri): String {
        val expected = secrets.get(KEY_OAUTH_STATE)
        secrets.put(KEY_OAUTH_STATE, null)
        uri.getQueryParameter("error")?.let { throw IOException("Strava-Anmeldung abgebrochen ($it)") }
        if (expected == null || uri.getQueryParameter("state") != expected) throw IOException("Strava-Antwort passt nicht zur Anmeldung")
        val code = uri.getQueryParameter("code") ?: throw IOException("Strava-Antwort ohne Code")
        // Direkt nach dem Wechsel vom Browser zurück ist das Netz der App oft noch gedrosselt
        // (Namensauflösung schlägt fehl). Netzfehler deshalb geduldig wiederholen, Ablehnungen nicht.
        var last: IOException? = null
        repeat(LOGIN_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(LOGIN_RETRY_MS)
            try {
                val name = strava.exchangeCode(code, uri.getQueryParameter("scope"))
                settings.update { it.copy(stravaAthleteName = name) }
                log.info(TAG, "Strava verbunden")
                return name
            } catch (e: ApiException) {
                throw e
            } catch (e: IOException) {
                if (e.message?.contains("activity:write") == true) throw e
                last = e
            }
        }
        throw last ?: IOException("Strava nicht erreichbar")
    }

    suspend fun disconnectStrava() {
        strava.disconnect()
        settings.update { it.copy(stravaAthleteName = "", stravaAutoUpload = false) }
    }

    companion object {
        const val STRAVA_REDIRECT = "ergcockpit://localhost/strava"
        private const val KEY_OAUTH_STATE = "strava_oauth_state"
        private const val TAG = "Cloud"
        private const val LOGIN_ATTEMPTS = 6
        private const val LOGIN_RETRY_MS = 3000L
    }
}
