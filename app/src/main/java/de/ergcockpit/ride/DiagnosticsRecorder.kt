package de.ergcockpit.ride

import android.util.Log
import de.ergcockpit.core.diag.RawPacketLog
import de.ergcockpit.core.diag.TickCsv
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.io.Writer
import java.util.UUID

/**
 * Diagnosemodus (Einstellungen → Diagnose): schreibt je Fahrt zusätzlich mit, was zur Fehlersuche gebraucht wird –
 * in den Ordner `files/diag/session_<id>/`:
 *
 * - [TICK_FILE]: eine Zeile je Sekundentakt ([TickCsv]) mit Zustand, Zwischenwerten und Verbindungen
 * - [EVENT_FILE]: Ereignisse der Fahrt, Bedienung, Kommandos an den Trainer mit Antwort, Verbindungswechsel,
 *   geänderte Einstellungen und alle Zeilen des App-Protokolls
 * - [RAW_FILE]: jedes empfangene Paket von Trainer und Gurt, unverändert ([RawPacketLog]; enthält damit auch
 *   das vollständige Roh-EKG und die Beschleunigung)
 * - [INFO_FILE]: Gerät, App-Version, Workout und Einstellungen beim Start
 *
 * Das Protokoll darf die Fahrt nie stören: Jeder Schreibfehler beendet nur das Mitschreiben.
 * Alle Methoden sind threadsicher (Takt, Bedienung und die Verbindungen schreiben aus verschiedenen Strängen).
 */
class DiagnosticsRecorder(
    private val dirFor: (Long) -> File,
    private val warn: (String) -> Unit = { Log.w("Diagnose", it) },
) {
    private var session: Long? = null

    /** Fahrt, deren Protokoll an einem Schreibfehler gescheitert ist – für sie wird nicht erneut begonnen */
    private var failed: Long? = null
    private var ticks: Writer? = null
    private var events: Writer? = null
    private var rawOut: OutputStream? = null
    private var flushedAtMs = 0L

    /** `true`, solange für eine Fahrt mitgeschrieben wird */
    @Volatile
    var active: Boolean = false
        private set

    @Synchronized
    fun isFor(sessionId: Long): Boolean = session == sessionId || failed == sessionId

    /** Beginnt oder setzt das Protokoll der Fahrt fort (nach einem Absturz wird angehängt). */
    @Synchronized
    fun begin(sessionId: Long, about: () -> String) {
        if (session == sessionId || failed == sessionId) return
        end()
        try {
            val dir = dirFor(sessionId).apply { mkdirs() }
            File(dir, INFO_FILE).takeIf { !it.exists() }?.writeText(about())
            ticks = textFile(File(dir, TICK_FILE), TickCsv.headerLine)
            events = textFile(File(dir, EVENT_FILE), EVENT_HEADER)
            // Nach einem Absturz kann das letzte Paket halb geschrieben sein: Die Fortsetzung bekommt eine eigene Datei,
            // damit dahinter nichts unlesbar wird.
            val rawFile = generateSequence(1) { it + 1 }
                .map { File(dir, rawFileName(it)) }
                .first { it.length() == 0L }
            rawOut = BufferedOutputStream(FileOutputStream(rawFile, false), BUFFER_BYTES).also { it.write(RawPacketLog.MAGIC) }
            session = sessionId
            active = true
        } catch (e: Exception) {
            fail(e, sessionId)
        }
    }

    /** Öffnet zum Anhängen; eine halb geschriebene letzte Zeile (Absturz) wird mit einem Zeilenende abgeschlossen. */
    private fun textFile(file: File, header: String): Writer {
        val length = file.length()
        val torn = length > 0 && RandomAccessFile(file, "r").use { it.seek(length - 1); it.read() != '\n'.code }
        return BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8), BUFFER_BYTES).also {
            if (length == 0L) it.write(header + "\n") else if (torn) it.write("\n")
        }
    }

    /** Zeile des Sekundentakts; schreibt alle [FLUSH_MS] auf die Platte. */
    @Synchronized
    fun tick(nowMs: Long, line: String) {
        val out = ticks ?: return
        try {
            out.write(line)
            out.write("\n")
            if (nowMs - flushedAtMs >= FLUSH_MS || nowMs < flushedAtMs) {
                flushedAtMs = nowMs
                out.flush()
                events?.flush()
                rawOut?.flush()
            }
        } catch (e: Exception) {
            fail(e)
        }
    }

    /** @param kind kurzes Schlagwort (z. B. `BEDIENUNG`, `KOMMANDO`, `VERBINDUNG`, `LOG/W`) */
    @Synchronized
    fun event(timeMs: Long, kind: String, text: String) {
        val out = events ?: return
        try {
            out.write("$timeMs;${TickCsv.cell(kind)};${TickCsv.cell(text)}\n")
        } catch (e: Exception) {
            fail(e)
        }
    }

    /** Rohpaket einer Verbindung; ohne laufendes Protokoll ohne Wirkung. */
    fun raw(timeMs: Long, source: Int, characteristic: UUID, value: ByteArray) {
        if (!active) return
        val bytes = RawPacketLog.encode(timeMs, source, characteristic, value)
        synchronized(this) {
            val out = rawOut ?: return
            try {
                out.write(bytes)
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /** Schreibt alle Puffer auf die Platte (z. B. am Fahrtende, bevor der Nachlauf beginnt). */
    @Synchronized
    fun flush() {
        try {
            ticks?.flush()
            events?.flush()
            rawOut?.flush()
        } catch (e: Exception) {
            fail(e)
        }
    }

    /**
     * Beendet das Protokoll nur, wenn es noch zu [sessionId] gehört – nach dem Nachlauf am Fahrtende darf eine
     * inzwischen begonnene neue Fahrt nicht angetastet werden.
     */
    @Synchronized
    fun endFor(sessionId: Long, timeMs: Long, note: String) {
        if (session != sessionId) return
        event(timeMs, "FAHRT", note)
        end()
    }

    @Synchronized
    fun end() {
        active = false
        runCatching { ticks?.close() }
        runCatching { events?.close() }
        runCatching { rawOut?.close() }
        ticks = null
        events = null
        rawOut = null
        session = null
    }

    private fun fail(e: Exception, sessionId: Long? = session) {
        runCatching { warn("Diagnoseprotokoll beendet: ${e.javaClass.simpleName}: ${e.message}") }
        end()
        failed = sessionId
    }

    companion object {
        const val TICK_FILE = "takt.csv"
        const val EVENT_FILE = "ereignisse.csv"
        const val RAW_FILE = "rohpakete.bin"
        const val INFO_FILE = "fahrt.txt"
        const val EVENT_HEADER = "zeit_ms;art;text"

        /** Rohpaket-Datei des n-ten Abschnitts einer Fahrt: `rohpakete.bin`, nach einer Unterbrechung `rohpakete_2.bin` … */
        fun rawFileName(part: Int): String = if (part <= 1) RAW_FILE else RAW_FILE.replace(".bin", "_$part.bin")
        private const val BUFFER_BYTES = 64 * 1024
        private const val FLUSH_MS = 5_000L
    }
}
