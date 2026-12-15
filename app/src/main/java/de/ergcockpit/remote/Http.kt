package de.ergcockpit.remote

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Antwort eines Dienstes mit Fehlerstatus. [retryable] trifft auf 429 und 5xx zu. */
class ApiException(val code: Int, message: String, val retryable: Boolean) : IOException(message)

/** Zugriff auf verschlüsselt abgelegte Geheimnisse; in Tests durch eine Map ersetzt. */
interface Secrets {
    fun get(name: String): String?
    fun put(name: String, value: String?)
}

/**
 * Führt HTTP-Anfragen aus und wiederholt sie nur dort, wo eine Wiederholung helfen kann:
 * bei Netzfehlern, 429 und 5xx. Inhaltliche Ablehnungen (4xx) kommen sofort als [ApiException] zurück.
 */
class HttpRunner(
    private val client: OkHttpClient,
    private val attempts: Int = 3,
    private val backoffMs: Long = 1500,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun execute(request: Request): String {
        var last: IOException? = null
        repeat(attempts) { attempt ->
            if (attempt > 0) pause(backoffMs * attempt)
            try {
                return withContext(io) {
                    client.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            val retryable = response.code == 429 || response.code >= 500
                            throw ApiException(response.code, "HTTP ${response.code}: ${body.take(300).ifBlank { response.message }}", retryable)
                        }
                        body
                    }
                }
            } catch (e: ApiException) {
                if (!e.retryable) throw e
                last = e
            } catch (e: IOException) {
                last = e
            }
        }
        throw last ?: IOException("Anfrage fehlgeschlagen")
    }

    companion object {
        fun defaultClient(userAgent: String): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build()) }
            .build()
    }
}

internal val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

internal fun JsonObject.number(key: String): Double? = text(key)?.toDoubleOrNull()

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonElement?.asText(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
