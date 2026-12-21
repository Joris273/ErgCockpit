package de.ergcockpit.remote

import de.ergcockpit.data.db.UploadStatus
import de.ergcockpit.data.db.UploadTarget
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Befund M6: Netzfehler bei Intervals.icu und Strava warten auf einen neuen Versuch, inhaltliche Fehler nicht. */
class UploadFailureTest {

    @Test
    fun `ohne Netz oder bei 429 und 5xx bleibt der Upload offen`() {
        for (target in listOf(UploadTarget.INTERVALS, UploadTarget.STRAVA, UploadTarget.INTERVALS_RPE)) {
            for (e in listOf(
                UnknownHostException("intervals.icu"),
                ConnectException("Verbindung abgelehnt"),
                SocketTimeoutException("timeout"),
                ApiException(503, "HTTP 503", retryable = true),
                ApiException(429, "HTTP 429", retryable = true),
            )) {
                assertEquals("$target / ${e.javaClass.simpleName}", UploadStatus.PENDING, uploadFailureStatus(target, e))
            }
        }
    }

    @Test
    fun `inhaltliche Fehler bleiben fehlgeschlagen`() {
        for (e in listOf(
            ApiException(401, "HTTP 401", retryable = false),
            ApiException(400, "HTTP 400", retryable = false),
            IOException("kein Intervals.icu-API-Key hinterlegt"),
            IllegalStateException("kaputt"),
        )) {
            assertEquals(e.message, UploadStatus.FAILED, uploadFailureStatus(UploadTarget.INTERVALS, e))
        }
    }
}
