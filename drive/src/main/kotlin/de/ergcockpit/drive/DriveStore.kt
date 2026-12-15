package de.ergcockpit.drive

/**
 * Gespeichertes Token. Zeitpunkte in Epoch-Millisekunden. [refreshRejected] markiert, dass Google
 * das Refresh-Token abgelehnt hat; das Token bleibt dann nur bis zur Neuverbindung gespeichert.
 */
data class DriveToken(
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiryTimeMs: Long = 0L,
    val refreshRejected: Boolean = false,
) {
    override fun toString() =
        "DriveToken(accessToken=***, refreshToken=***, expiryTimeMs=$expiryTimeMs, refreshRejected=$refreshRejected)"
}

/**
 * Persistenz, die der Aufrufer bereitstellt (z. B. verschlüsselter Speicher der App).
 * Gemerkte IDs: Schlüssel `folder:<Ordnername>` (Wert: Ordner-ID) und
 * `<folderId>/<Dateiname>` (Wert: Datei-ID). Beides muss dauerhaft gespeichert werden.
 */
interface DriveStore {
    fun loadToken(): DriveToken?
    fun saveToken(token: DriveToken)
    fun clearToken()
    fun loadFileIds(): Map<String, String>
    fun saveFileIds(ids: Map<String, String>)
}
