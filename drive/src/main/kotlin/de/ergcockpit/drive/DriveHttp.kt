package de.ergcockpit.drive

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Antwort eines HTTP-Aufrufs; der Body ist vollständig gelesen. */
internal class HttpReply(val status: Int, val body: String)

internal const val NO_CREDENTIALS =
    "Es sind keine Google-Zugangsdaten hinterlegt. Bitte in den Einstellungen Client-ID und Client-Secret eintragen."

internal const val NOT_CONNECTED = "Google Drive ist nicht verbunden."

/** Kopie des Clients mit Zeitgrenzen für Verbindungsaufbau, Lesen und Schreiben. */
internal fun timeoutClient(base: OkHttpClient, timeoutMs: Long): OkHttpClient = base.newBuilder()
    .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
    .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
    .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
    .build()

/**
 * Liest JSON als Objekt; null bei ungültigem JSON oder anderer Form. Die Parser-Meldung wird bewusst
 * verworfen, weil sie Textausschnitte enthalten kann (etwa Tokens oder das Client-Secret).
 */
internal fun parseObject(text: String): Obj? = try {
    Dyn.obj(Dyn.parse(text))
} catch (e: Exception) {
    null
}

/** Kurzform einer Fehlantwort wie in der Vorlage: Status und die ersten 200 Zeichen. */
internal fun shortReply(reply: HttpReply): String = "HTTP ${reply.status}: ${reply.body.take(200)}"
