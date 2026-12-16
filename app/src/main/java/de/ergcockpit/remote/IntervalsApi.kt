package de.ergcockpit.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.time.LocalDate

/** Radsport-Profil des Athleten bei Intervals.icu. */
data class IcuProfile(
    val athleteId: String,
    val name: String,
    val ftpW: Int?,
    /** eigene Indoor-FTP, falls gepflegt */
    val indoorFtpW: Int?,
    val lthr: Int?,
    val maxHr: Int?,
    val restingHr: Int?,
    val weightKg: Double?,
    /** Zonenobergrenzen in bpm */
    val hrZonesBpm: List<Int>,
    /** Zonenobergrenzen in % FTP; 999 = nach oben offen */
    val powerZonesPct: List<Int>,
    /** Sweet-Spot-Band in % FTP; Intervals.icu führt es getrennt von den Leistungszonen */
    val sweetSpotMinPct: Int? = null,
    val sweetSpotMaxPct: Int? = null,
)

/**
 * Intervals.icu-API mit persönlichem API-Key (Basic Auth, Benutzer `API_KEY`).
 * Die Athleten-Kennung `0` steht für den Besitzer des Schlüssels.
 */
class IntervalsApi(
    private val http: HttpRunner,
    private val baseUrl: () -> String,
    private val apiKey: () -> String?,
) {
    val configured: Boolean get() = !apiKey().isNullOrBlank()

    private fun url(path: String, build: HttpUrl.Builder.() -> Unit = {}): HttpUrl {
        val base = baseUrl().trim().trimEnd('/').toHttpUrlOrNull() ?: throw IOException("ungültige Intervals.icu-Adresse")
        return base.newBuilder().addPathSegments("api/v1/$path").apply(build).build()
    }

    private fun request(url: HttpUrl): Request.Builder {
        val key = apiKey()?.trim().takeUnless { it.isNullOrEmpty() } ?: throw IOException("kein Intervals.icu-API-Key hinterlegt")
        return Request.Builder().url(url).header("Authorization", Credentials.basic("API_KEY", key)).header("Accept", "application/json")
    }

    suspend fun profile(): IcuProfile {
        val athlete = lenientJson.parseToJsonElement(http.execute(request(url("athlete/0")).build())) as? JsonObject
            ?: throw IOException("unerwartete Antwort auf die Profilabfrage")
        return parseProfile(athlete)
    }

    /** Geplante Workouts im Zeitraum, mit aufgelösten Watt- und HF-Zielen (`resolve=true`). */
    suspend fun plannedWorkouts(oldest: LocalDate, newest: LocalDate): List<JsonObject> {
        val body = http.execute(
            request(
                url("athlete/0/events") {
                    addQueryParameter("oldest", oldest.toString())
                    addQueryParameter("newest", newest.toString())
                    addQueryParameter("category", "WORKOUT")
                    addQueryParameter("resolve", "true")
                },
            ).build(),
        )
        val events = lenientJson.parseToJsonElement(body) as? JsonArray ?: throw IOException("unerwartete Antwort auf die Kalenderabfrage")
        return events.filterIsInstance<JsonObject>().filter { event ->
            val type = event.text("type")
            type == null || type in RIDE_TYPES
        }
    }

    /**
     * Lädt eine FIT-Datei hoch.
     * @return Kennung der angelegten Aktivität
     */
    suspend fun upload(file: File, name: String, externalId: String): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody("application/octet-stream".toMediaType()))
            .build()
        val response = http.execute(
            request(
                url("athlete/0/activities") {
                    addQueryParameter("name", name)
                    addQueryParameter("external_id", externalId)
                },
            ).post(body).build(),
        )
        val json = lenientJson.parseToJsonElement(response) as? JsonObject ?: throw IOException("unerwartete Antwort auf den Upload")
        return json.text("id")
            ?: ((json["activities"] as? JsonArray)?.firstOrNull() as? JsonObject)?.text("id")
            ?: throw IOException("Upload ohne Aktivitäts-Kennung beantwortet")
    }

    /**
     * Trägt die subjektive Anstrengung (RPE 1–10) in die Aktivität ein (`icu_rpe`, wie die Eingabe in
     * Intervals.icu selbst). Die Exporter lesen sie von dort für die Berichte.
     */
    suspend fun setRpe(activityId: String, rpe: Int) {
        val body = "{\"icu_rpe\":${rpe.coerceIn(1, 10)}}".toRequestBody("application/json".toMediaType())
        http.execute(request(url("activity/$activityId")).put(body).build())
    }

    /**
     * Prüft, ob Intervals.icu in der hochgeladenen Aktivität einen DFA-a1-Stream erkannt hat.
     * @return `null`, wenn sich das (noch) nicht feststellen lässt
     */
    suspend fun hasDfaStream(activityId: String): Boolean? {
        val body = try {
            http.execute(request(url("activity/$activityId/streams") { addQueryParameter("types", "dfa_a1") }).build())
        } catch (e: ApiException) {
            return null
        }
        val streams = lenientJson.parseToJsonElement(body) as? JsonArray ?: return null
        return streams.filterIsInstance<JsonObject>().any { stream ->
            stream.text("type") == "dfa_a1" && (stream["data"] as? JsonArray)?.any { it !is JsonNull } == true
        }
    }

    companion object {
        private val RIDE_TYPES = setOf("Ride", "VirtualRide", "GravelRide", "MountainBikeRide", "EBikeRide")

        fun parseProfile(athlete: JsonObject): IcuProfile {
            val settings = (athlete["sportSettings"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            val ride = settings.firstOrNull { s -> (s["types"] as? JsonArray)?.any { it.asText() == "Ride" } == true }
                ?: settings.firstOrNull()

            fun ints(key: String) = (ride?.get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() }.orEmpty()

            return IcuProfile(
                athleteId = athlete.text("id").orEmpty(),
                name = athlete.text("name") ?: listOfNotNull(athlete.text("firstname"), athlete.text("lastname")).joinToString(" "),
                ftpW = ride?.number("ftp")?.toInt()?.takeIf { it > 0 },
                indoorFtpW = ride?.number("indoor_ftp")?.toInt()?.takeIf { it > 0 },
                lthr = ride?.number("lthr")?.toInt()?.takeIf { it > 0 },
                maxHr = ride?.number("max_hr")?.toInt()?.takeIf { it > 0 },
                restingHr = athlete.number("icu_resting_hr")?.toInt()?.takeIf { it > 0 },
                weightKg = athlete.number("icu_weight")?.takeIf { it > 0 },
                hrZonesBpm = ints("hr_zones"),
                powerZonesPct = ints("power_zones"),
                sweetSpotMinPct = ride?.number("sweet_spot_min")?.toInt()?.takeIf { it > 0 },
                sweetSpotMaxPct = ride?.number("sweet_spot_max")?.toInt()?.takeIf { it > 0 },
            )
        }
    }
}
