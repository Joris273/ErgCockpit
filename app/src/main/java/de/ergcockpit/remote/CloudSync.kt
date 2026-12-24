package de.ergcockpit.remote

import android.net.Uri
import de.ergcockpit.core.domain.PLAUSIBLE_FTP_W
import de.ergcockpit.core.workout.IcuWorkoutParser
import de.ergcockpit.data.AppLog
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.WorkoutRepository
import kotlinx.coroutines.delay
import java.io.IOException
import java.security.SecureRandom
import java.time.LocalDate

/**
 * Ergebnis des Profilabgleichs; [rejected] nennt Werte, die als unplausibel nicht übernommen wurden.
 *
 * @param keptTestFtpW FTP aus einem Test, die statt des älteren Profilwerts stehen bleibt
 */
class ProfileSyncResult(val profile: IcuProfile, val rejected: List<String>, val keptTestFtpW: Int? = null) {
    /** kurzer Zusatz für die Meldung an den Nutzer; leer, wenn alles übernommen wurde */
    val notice: String
        get() = listOfNotNull(
            keptTestFtpW?.let { " – FTP $it W aus dem Test bleibt" },
            if (rejected.isEmpty()) null else " – nicht übernommen (unplausibel): ${rejected.joinToString()}",
        ).joinToString("")
}

/** Abgleich mit Intervals.icu (Profil, Kalender) und die Strava-Anmeldung. */
class CloudSync(
    private val intervals: IntervalsApi,
    private val strava: StravaApi,
    private val secrets: Secrets,
    private val settings: SettingsStore,
    private val workouts: WorkoutRepository,
    private val log: AppLog,
) {
    /**
     * Übernimmt FTP (Indoor-FTP, falls gepflegt), Schwellen, Gewicht und Zonen aus dem Profil. Werte außerhalb
     * plausibler Bereiche (Befund M13) werden nicht übernommen – es bleibt der bisherige Wert, und
     * [ProfileSyncResult.rejected] nennt sie, damit die Oberfläche es melden kann.
     */
    suspend fun syncProfile(): ProfileSyncResult {
        val p = intervals.profile()
        val rejected = ArrayList<String>()
        fun <T : Comparable<T>> T?.checked(range: ClosedRange<T>, label: String): T? = this?.let {
            if (it in range) it else null.also { _ -> rejected += "$label $it" }
        }
        fun List<Int>.checkedZones(range: IntRange, label: String): List<Int> = when {
            isEmpty() -> this
            zipWithNext().all { (a, b) -> b > a } && all { it in range || it == OPEN_ZONE } -> this
            else -> emptyList<Int>().also { rejected += "$label $this" }
        }
        val ftp = (p.indoorFtpW ?: p.ftpW).checked(PLAUSIBLE_FTP_W, "FTP")
        val lthr = p.lthr.checked(HR_RANGE, "LTHR")
        val maxHr = p.maxHr.checked(HR_RANGE, "HFmax")
        val restingHr = p.restingHr.checked(RESTING_HR_RANGE, "Ruhepuls")
        val weight = p.weightKg?.takeIf { it.isFinite() }.checked(WEIGHT_RANGE, "Gewicht")
        val hrZones = p.hrZonesBpm.checkedZones(HR_RANGE, "HF-Zonen")
        val powerZones = p.powerZonesPct.checkedZones(POWER_ZONE_RANGE, "Leistungszonen")
        var keptTestFtp: Int? = null
        settings.update { before ->
            val s = if (ftp != null) before.withProfileFtp(ftp) else before
            keptTestFtp = s.ftpW.takeIf { s.ftpFromTest }
            s.copy(
                lthr = lthr ?: s.lthr,
                maxHr = maxHr ?: s.maxHr,
                restingHr = restingHr ?: s.restingHr,
                weightKg = weight ?: s.weightKg,
                hrZonesBpm = hrZones.ifEmpty { s.hrZonesBpm },
                powerZonesPct = powerZones.ifEmpty { s.powerZonesPct },
                sweetSpotMinPct = p.sweetSpotMinPct ?: s.sweetSpotMinPct,
                sweetSpotMaxPct = p.sweetSpotMaxPct ?: s.sweetSpotMaxPct,
                intervalsAthleteName = p.name,
                profileSyncedMs = System.currentTimeMillis(),
            )
        }
        if (rejected.isEmpty()) {
            log.info(TAG, "Profil von Intervals.icu übernommen")
        } else {
            log.warn(TAG, "Profil übernommen, unplausible Werte behalten den bisherigen Stand: ${rejected.joinToString()}")
        }
        return ProfileSyncResult(p, rejected, keptTestFtp)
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
        val state = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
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

        // plausible Bereiche der Profilwerte (Befund M13)
        private val HR_RANGE = 30..240
        private val RESTING_HR_RANGE = 25..120
        private val WEIGHT_RANGE = 30.0..250.0
        private val POWER_ZONE_RANGE = 1..400

        /** Intervals.icu kennzeichnet die nach oben offene Zone mit 999 */
        private const val OPEN_ZONE = 999
        private const val LOGIN_ATTEMPTS = 6
        private const val LOGIN_RETRY_MS = 3000L
    }
}
