package de.ergcockpit.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import de.ergcockpit.data.db.EventLogDao
import de.ergcockpit.data.db.EventLogEntity
import de.ergcockpit.remote.Secrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Einstellungen als ein JSON-Dokument im DataStore. */
class SettingsStore(context: Context, scope: CoroutineScope, private val json: Json) {
    private val store = context.applicationContext.settingsDataStore
    private val key = stringPreferencesKey("settings_json")

    private fun decode(prefs: Preferences): AppSettings =
        prefs[key]?.let { text -> runCatching { json.decodeFromString<AppSettings>(text) }.getOrNull() } ?: AppSettings()

    /** aktueller Stand; der erste Wert wird einmalig synchron gelesen, damit die App nie mit Standardwerten startet */
    val settings: StateFlow<AppSettings> = store.data.map(::decode)
        .stateIn(scope, SharingStarted.Eagerly, runBlocking { decode(store.data.first()) })

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs -> prefs[key] = json.encodeToString(AppSettings.serializer(), transform(decode(prefs))) }
    }
}

/**
 * Geheimnisse (Intervals-API-Key, Strava-Secret und -Tokens), mit einem Schlüssel aus dem
 * Android Keystore verschlüsselt (AES-256-GCM). Der Schlüssel verlässt den Keystore nie;
 * in den Preferences liegen nur IV und Chiffrat.
 */
class SecretStore(context: Context) : Secrets {
    private val prefs = context.applicationContext.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val changes = MutableStateFlow(0)

    /** zählt bei jeder Änderung hoch, damit Oberflächen neu lesen können */
    val version: StateFlow<Int> get() = changes

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    @Synchronized
    override fun put(name: String, value: String?) {
        if (value.isNullOrEmpty()) {
            prefs.edit().remove(name).apply()
        } else {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP)
            prefs.edit().putString(name, blob).apply()
        }
        changes.value++
    }

    @Synchronized
    override fun get(name: String): String? {
        val blob = prefs.getString(name, null) ?: return null
        return try {
            val (iv, data) = blob.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (e: Exception) {
            // Schlüssel verloren (z. B. nach dem Zurückspielen einer Sicherung): Eintrag ist wertlos
            Log.w("SecretStore", "Eintrag $name nicht lesbar: ${e.javaClass.simpleName}")
            null
        }
    }

    fun has(name: String): Boolean = prefs.contains(name)

    companion object {
        const val INTERVALS_API_KEY = "intervals_api_key"
        const val STRAVA_CLIENT_SECRET = "strava_client_secret"
        const val STRAVA_ACCESS_TOKEN = "strava_access_token"
        const val STRAVA_REFRESH_TOKEN = "strava_refresh_token"
        const val STRAVA_EXPIRES_AT = "strava_expires_at"

        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "ergcockpit.secrets.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/** Ereignisprotokoll für die Fehlersuche: Logcat und Datenbank (in den Einstellungen einsehbar). */
class AppLog(private val dao: EventLogDao, private val scope: CoroutineScope) {
    /** laufende Aufzeichnung, der neue Einträge zugeordnet werden */
    @Volatile
    var sessionId: Long? = null
    private var written = 0

    fun info(tag: String, message: String) = write("I", tag, message)

    fun warn(tag: String, message: String) = write("W", tag, message)

    private fun write(level: String, tag: String, message: String) {
        if (level == "W") Log.w(tag, message) else Log.i(tag, message)
        val row = EventLogEntity(sessionId = sessionId, timeMs = System.currentTimeMillis(), level = level, tag = tag, message = message)
        scope.launch {
            dao.insert(row)
            if (++written % 200 == 0) dao.prune(KEEP)
        }
    }

    private companion object {
        const val KEEP = 2000
    }
}
