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
import kotlinx.coroutines.CancellationException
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
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/**
 * Einstellungen als ein JSON-Dokument im DataStore.
 *
 * Lässt sich das Dokument nicht lesen (Befund H6), gelten Standardwerte, der Rohtext wird zuerst als Datei
 * gesichert und [readError] meldet es der Oberfläche. Überschrieben wird das unlesbare Dokument erst, wenn diese
 * Sicherung gelungen ist – sonst bleibt jede Änderung aus, damit FTP, Zonen und HR+-Grenzen nicht verloren gehen.
 */
class SettingsStore(context: Context, scope: CoroutineScope, private val json: Json) {
    private val store = context.applicationContext.settingsDataStore
    private val key = stringPreferencesKey("settings_json")
    private val dir = context.applicationContext.filesDir
    private val unreadable = MutableStateFlow<String?>(null)
    private var backedUp: String? = null

    /** Hinweis, wenn die gespeicherten Einstellungen nicht lesbar waren; `null` = alles in Ordnung */
    val readError: StateFlow<String?> get() = unreadable

    /** Der Nutzer hat den Hinweis gelesen. Bleibt das Dokument unlesbar und ungesichert, bleibt er stehen. */
    fun acknowledgeReadError() {
        if (backedUp != null) unreadable.value = null
    }

    private fun decode(prefs: Preferences): AppSettings {
        val text = prefs[key] ?: return AppSettings()
        return try {
            json.decodeFromString<AppSettings>(text)
        } catch (e: IllegalArgumentException) { // SerializationException ist eine IllegalArgumentException
            onUnreadable(text, e)
            AppSettings()
        }
    }

    @Synchronized
    private fun onUnreadable(text: String, e: Exception) {
        if (backedUp == text) return
        val file = File(dir, "einstellungen_unlesbar_${System.currentTimeMillis()}.json")
        val saved = try {
            file.writeText(text)
            true
        } catch (io: IOException) {
            Log.w(TAG, "Sicherung der unlesbaren Einstellungen fehlgeschlagen: ${io.message}")
            false
        }
        if (saved) backedUp = text
        Log.w(TAG, "Einstellungen nicht lesbar (${e.javaClass.simpleName}): ${e.message}")
        unreadable.value = if (saved) {
            "Gespeicherte Einstellungen waren nicht lesbar – es gelten Standardwerte. FTP, Zonen und HR+-Grenzen " +
                "bitte prüfen. Kopie: ${file.name}"
        } else {
            "Gespeicherte Einstellungen sind nicht lesbar und konnten nicht gesichert werden – Änderungen werden " +
                "nicht gespeichert."
        }
    }

    /** aktueller Stand; der erste Wert wird einmalig synchron gelesen, damit die App nie mit Standardwerten startet */
    val settings: StateFlow<AppSettings> = store.data.map(::decode)
        .stateIn(scope, SharingStarted.Eagerly, runBlocking { decode(store.data.first()) })

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val current = decode(prefs)
            val text = prefs[key]
            // unlesbar und nicht gesichert: nichts überschreiben
            if (text != null && unreadable.value != null && backedUp != text) return@edit
            prefs[key] = json.encodeToString(AppSettings.serializer(), transform(current))
        }
    }

    private companion object {
        const val TAG = "Einstellungen"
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
            try {
                val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
                val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
                val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP)
                prefs.edit().putString(name, blob).apply()
            } catch (e: Exception) {
                // Keystore nicht nutzbar: nichts speichern statt abstürzen; has() zeigt dann „nicht hinterlegt“ (Befund N6)
                Log.w("SecretStore", "Eintrag $name nicht gespeichert: ${e.javaClass.simpleName}")
            }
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

    /** `true` nur, wenn der Eintrag auch entschlüsselt werden kann (nach Schlüsselverlust sonst irreführend, Befund N6) */
    fun has(name: String): Boolean = !get(name).isNullOrEmpty()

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
    private val written = AtomicInteger()

    /** bekommt jede Zeile zusätzlich (Diagnoseprotokoll der laufenden Fahrt); darf nichts werfen */
    @Volatile
    var mirror: ((level: String, tag: String, message: String) -> Unit)? = null

    fun info(tag: String, message: String) = write("I", tag, message)

    fun warn(tag: String, message: String) = write("W", tag, message)

    private fun write(level: String, tag: String, message: String) {
        if (level == "W") Log.w(tag, message) else Log.i(tag, message)
        mirror?.let { runCatching { it(level, tag, message) } }
        val row = EventLogEntity(sessionId = sessionId, timeMs = System.currentTimeMillis(), level = level, tag = tag, message = message)
        scope.launch {
            // Das Protokoll darf nie selbst einen Fehler auslösen (Befund N5): voller Speicher o. Ä. nur in Logcat
            try {
                dao.insert(row)
                if (written.incrementAndGet() % 200 == 0) dao.prune(KEEP)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AppLog", "Protokolleintrag nicht gespeichert: ${e.message}")
            }
        }
    }

    private companion object {
        const val KEEP = 2000
    }
}
