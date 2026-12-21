package de.ergcockpit.ride

import de.ergcockpit.core.diag.RawPacketLog
import de.ergcockpit.core.diag.TickCsv
import de.ergcockpit.core.protocol.BleUuids
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Diagnoseprotokoll auf der Platte: Dateien, Fortsetzen nach einem Absturz, Verhalten bei Schreibfehlern. */
class DiagnosticsRecorderTest {

    private val root: File = Files.createTempDirectory("diag").toFile()
    private val warnings = ArrayList<String>()
    private val recorder = DiagnosticsRecorder({ File(root, "session_$it") }, { warnings += it })

    @After
    fun cleanup() {
        recorder.end()
        root.deleteRecursively()
    }

    private fun file(name: String, session: Long = 7) = File(File(root, "session_$session"), name)

    private fun lines(name: String) = file(name).readLines()

    @Test
    fun `eine Fahrt - Kopfzeilen, Takt, Ereignisse und Rohpakete landen in ihren Dateien`() {
        assertFalse(recorder.active)
        recorder.raw(1, RawPacketLog.SOURCE_HEART, BleUuids.HRS_MEASUREMENT, byteArrayOf(1)) // ohne Protokoll ohne Wirkung
        recorder.event(1, "LOG/I", "vor dem Start")
        assertFalse(root.listFiles()!!.isNotEmpty())

        recorder.begin(7) { "Fahrt 7" }
        assertTrue(recorder.active)
        assertTrue(recorder.isFor(7))
        assertFalse(recorder.isFor(8))
        recorder.tick(1000, "a;b")
        recorder.event(1001, "BEDIENUNG", "Start; mit Semikolon\nund Zeilenumbruch")
        recorder.raw(1002, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_INDOOR_BIKE_DATA, byteArrayOf(0x44, 0x00, 0x10))
        recorder.raw(1003, RawPacketLog.SOURCE_HEART, BleUuids.HRS_MEASUREMENT, byteArrayOf(0x10, 0x60))
        recorder.tick(2000, "c;d")
        recorder.end()
        assertFalse(recorder.active)

        assertEquals("Fahrt 7", file(DiagnosticsRecorder.INFO_FILE).readText())
        assertEquals(listOf(TickCsv.headerLine, "a;b", "c;d"), lines(DiagnosticsRecorder.TICK_FILE))
        assertEquals(
            listOf(DiagnosticsRecorder.EVENT_HEADER, "1001;BEDIENUNG;Start, mit Semikolon und Zeilenumbruch"),
            lines(DiagnosticsRecorder.EVENT_FILE),
        )
        val packets = file(DiagnosticsRecorder.RAW_FILE).inputStream().use(RawPacketLog::read)
        assertEquals(listOf(1002L, 1003L), packets.map { it.timeMs })
        assertEquals(listOf(RawPacketLog.SOURCE_TRAINER, RawPacketLog.SOURCE_HEART), packets.map { it.source })
        assertArrayEquals(byteArrayOf(0x44, 0x00, 0x10), packets[0].value)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `Takt schreibt spaetestens nach fuenf Sekunden auf die Platte - ein Absturz kostet hoechstens diese Spanne`() {
        recorder.begin(7) { "x" }
        recorder.tick(10_000, "erste")
        recorder.event(10_001, "LOG/I", "Ereignis")
        recorder.tick(11_000, "zweite")
        assertEquals("erster Takt schreibt sofort", listOf(TickCsv.headerLine, "erste"), lines(DiagnosticsRecorder.TICK_FILE))
        recorder.tick(15_000, "dritte")
        assertEquals(listOf(TickCsv.headerLine, "erste", "zweite", "dritte"), lines(DiagnosticsRecorder.TICK_FILE))
        assertEquals(2, lines(DiagnosticsRecorder.EVENT_FILE).size)
    }

    @Test
    fun `Fortsetzen nach Absturz - Text wird angehaengt, halbe Zeile abgeschlossen, Rohpakete in neuer Datei`() {
        recorder.begin(7) { "Start" }
        recorder.tick(1000, "a;b")
        recorder.raw(1001, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_INDOOR_BIKE_DATA, byteArrayOf(1, 2, 3))
        recorder.end()
        // Absturz mitten im Schreiben: halbe Zeile im Takt, halbes Paket im Mitschnitt
        file(DiagnosticsRecorder.TICK_FILE).appendText("c;")
        file(DiagnosticsRecorder.RAW_FILE).appendBytes(byteArrayOf(9, 9, 9, 9, 9))

        recorder.begin(7) { "darf die Startangaben nicht überschreiben" }
        recorder.tick(3000, "e;f")
        recorder.raw(3001, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_INDOOR_BIKE_DATA, byteArrayOf(4, 5))
        recorder.end()

        assertEquals("Start", file(DiagnosticsRecorder.INFO_FILE).readText())
        assertEquals(listOf(TickCsv.headerLine, "a;b", "c;", "e;f"), lines(DiagnosticsRecorder.TICK_FILE))
        assertEquals("kein zweiter Kopf", 1, lines(DiagnosticsRecorder.EVENT_FILE).size)
        val first = file(DiagnosticsRecorder.RAW_FILE).inputStream().use(RawPacketLog::read)
        val second = file(DiagnosticsRecorder.rawFileName(2)).inputStream().use(RawPacketLog::read)
        assertEquals("rohpakete_2.bin", DiagnosticsRecorder.rawFileName(2))
        assertEquals(listOf(1001L), first.map { it.timeMs })
        assertEquals(listOf(3001L), second.map { it.timeMs })
    }

    @Test
    fun `Wechsel der Fahrt - das alte Protokoll wird geschlossen, das neue bekommt eigene Dateien`() {
        recorder.begin(7) { "sieben" }
        recorder.tick(1000, "a")
        recorder.begin(8) { "acht" }
        assertTrue(recorder.isFor(8))
        assertFalse(recorder.isFor(7))
        recorder.tick(2000, "b")
        recorder.end()
        assertEquals(listOf(TickCsv.headerLine, "a"), lines(DiagnosticsRecorder.TICK_FILE))
        assertEquals(listOf(TickCsv.headerLine, "b"), file(DiagnosticsRecorder.TICK_FILE, session = 8).readLines())
    }

    @Test
    fun `Nachlauf - flush schreibt sofort, endFor schliesst nur die eigene Fahrt`() {
        recorder.begin(7) { "x" }
        recorder.tick(10_000, "erste")
        recorder.tick(10_500, "zweite") // innerhalb der 5-s-Spanne noch gepuffert
        recorder.raw(10_600, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_CONTROL_POINT, byteArrayOf(0x80.toByte(), 0x01, 0x01))
        recorder.flush()
        assertEquals(listOf(TickCsv.headerLine, "erste", "zweite"), lines(DiagnosticsRecorder.TICK_FILE))
        assertEquals(listOf(10_600L), file(DiagnosticsRecorder.RAW_FILE).inputStream().use(RawPacketLog::read).map { it.timeMs })
        assertTrue("flush beendet das Protokoll nicht", recorder.active)

        recorder.endFor(8, 11_000, "fremde Fahrt")
        assertTrue("eine andere Fahrt darf dieses Protokoll nicht schliessen", recorder.active)

        recorder.raw(12_000, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_CONTROL_POINT, byteArrayOf(0x80.toByte(), 0x00, 0x01))
        recorder.endFor(7, 15_000, "Mitschnitt endet")
        assertFalse(recorder.active)
        assertEquals("15000;FAHRT;Mitschnitt endet", lines(DiagnosticsRecorder.EVENT_FILE).last())
        assertEquals(
            listOf(10_600L, 12_000L),
            file(DiagnosticsRecorder.RAW_FILE).inputStream().use(RawPacketLog::read).map { it.timeMs },
        )

        // Nachlauf einer alten Fahrt trifft auf eine schon begonnene neue: keine Wirkung
        recorder.begin(8) { "acht" }
        recorder.endFor(7, 16_000, "zu spät")
        assertTrue(recorder.active)
        assertTrue(recorder.isFor(8))
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `Schreibfehler - das Protokoll endet still, wird fuer diese Fahrt nicht erneut versucht und stoert niemanden`() {
        File(root, "session_9").writeText("eine Datei, wo der Ordner hin soll")
        var asked = 0
        repeat(3) { recorder.begin(9) { asked++; "x" } }
        assertFalse(recorder.active)
        assertTrue("gilt als behandelt, damit nicht jede Sekunde neu begonnen wird", recorder.isFor(9))
        assertEquals(1, warnings.size)
        assertEquals(1, asked)
        recorder.tick(1000, "a")
        recorder.event(1000, "LOG/I", "b")
        recorder.raw(1000, RawPacketLog.SOURCE_HEART, BleUuids.HRS_MEASUREMENT, byteArrayOf(1))

        recorder.begin(7) { "x" } // die nächste Fahrt schreibt wieder
        assertTrue(recorder.active)
    }
}
