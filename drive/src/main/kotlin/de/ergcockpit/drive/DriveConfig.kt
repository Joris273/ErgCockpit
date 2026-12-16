package de.ergcockpit.drive

/** Berechtigungsumfang: nur die von der App selbst angelegten Dateien. */
const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"

/** Standardname des Zielordners, wenn keine feste Ordner-ID hinterlegt ist. */
const val DEFAULT_FOLDER_NAME = "NotebookLM_Intervals"

/** Basis-URLs der Google-Dienste. Standard ist Google; Tests setzen eigene Adressen. */
data class DriveEndpoints(
    val authUrl: String = "https://accounts.google.com/o/oauth2/v2/auth",
    val tokenUrl: String = "https://oauth2.googleapis.com/token",
    val filesUrl: String = "https://www.googleapis.com/drive/v3/files",
    val uploadUrl: String = "https://www.googleapis.com/upload/drive/v3/files",
) {
    companion object {
        val GOOGLE = DriveEndpoints()
    }
}

/** Zeitgrenzen und Wiederholungen der Python-Vorlage. */
internal object DriveTuning {
    const val REQUEST_TIMEOUT_MS = 15_000L
    const val UPLOAD_TIMEOUT_MS = 60_000L
    const val TOKEN_TIMEOUT_MS = 20_000L
    const val MAX_RETRIES = 3
    const val RETRY_BASE_DELAY_MS = 2_000L
    const val TOKEN_EXPIRY_MARGIN_MS = 60_000L
    const val DEFAULT_EXPIRES_IN_S = 3_600L
    const val AUTH_TIMEOUT_MS = 300_000L
    const val TOKEN_RETRY_ATTEMPTS = 10
    const val TOKEN_RETRY_DELAY_MS = 3_000L
    const val ACCEPT_POLL_MS = 200
    const val BROWSER_READ_TIMEOUT_MS = 5_000
    const val MAX_HEADER_LINES = 100
}

/** Allgemeiner Drive-Fehler mit einer für Endnutzer verständlichen Meldung. */
open class DriveException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Drive war auch nach den Wiederholungen vorübergehend nicht nutzbar (kein Netz, Zeitüberschreitung, Ratenlimit,
 * Serverfehler); später erneut versuchen.
 */
class DriveUnreachableException(message: String) : DriveException(message)

/** Google lehnt das Refresh-Token ab (abgelaufen oder widerrufen). */
class RefreshRejectedException(message: String) : DriveException(message)

/** Die Anmeldung wurde durch den Aufrufer abgebrochen (shouldCancel oder close()). */
class AuthCancelledException(message: String) : DriveException(message)
