package de.ergcockpit.ride

import de.ergcockpit.core.engine.AccPacket
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Schreibt die Beschleunigungs-Rohdaten einer Fahrt mit (Format siehe `FitArchive.accFile`), damit sich die
 * Atemfrequenz später nachprüfen und der Schätzer an echten Daten verbessern lässt. Etwa 1 MB je Stunde.
 *
 * Nicht threadsicher: wird nur vom Engine-Dispatcher aufgerufen.
 */
class AccRecorder(private val fileFor: (Long) -> File) {
    private var out: OutputStream? = null
    private var openFor: Long? = null
    private var flushedAtMs = 0L

    fun write(sessionId: Long, packet: AccPacket) {
        if (openFor != sessionId) {
            close()
            out = runCatching { BufferedOutputStream(FileOutputStream(fileFor(sessionId), true), BUFFER_BYTES) }.getOrNull()
            openFor = sessionId
        }
        val stream = out ?: return
        val f = packet.frame
        val n = f.size
        val buf = ByteBuffer.allocate(HEADER_BYTES + n * SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(packet.timeMs)
        buf.putShort(packet.rateHz.toShort())
        buf.putShort(n.toShort())
        for (i in 0 until n) {
            buf.putShort(f.xMg[i].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            buf.putShort(f.yMg[i].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            buf.putShort(f.zMg[i].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        runCatching { stream.write(buf.array()) }
        // Befund N3: regelmäßig auf die Platte, damit nach einem Absturz nicht die ganze Datei leer ist
        if (packet.timeMs - flushedAtMs >= FLUSH_MS || packet.timeMs < flushedAtMs) {
            runCatching { stream.flush() }
            flushedAtMs = packet.timeMs
        }
    }

    fun close() {
        runCatching { out?.close() }
        out = null
        openFor = null
    }

    private companion object {
        const val HEADER_BYTES = 12
        const val SAMPLE_BYTES = 6
        const val BUFFER_BYTES = 64 * 1024
        const val FLUSH_MS = 5_000L
    }
}
