package de.ergcockpit.core.diag

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.engine.EngineConfig
import de.ergcockpit.core.engine.HeartPacket
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.engine.TickResult
import de.ergcockpit.core.engine.TrainerData
import de.ergcockpit.core.protocol.BleUuids
import de.ergcockpit.core.protocol.HeartRateMeasurement
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Diagnoseprotokoll: Taktzeile (eine je Engine-Sekunde) und Rohpaket-Mitschnitt. */
class DiagnosticsTest {

    private var nowMs = 1_797_000_000_000L

    private fun engine() = RideEngine(
        Workout(
            id = "diag", name = "Diagnose", source = WorkoutSource.FILE_ZWO,
            steps = listOf(WorkoutStep("Block", 600, PowerSpec.Watts(150.0), kind = StepKind.STEADY)),
        ),
        EngineConfig(athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185), softStartSeconds = 0),
    )

    private fun RideEngine.second(powerW: Int = 150, bpm: Int? = 130): TickResult {
        nowMs += 1000
        onTrainerData(TrainerData(nowMs, powerW, 90.0, null))
        if (bpm != null) onHeartRate(HeartPacket(nowMs, HeartRateMeasurement(bpm, true, null, listOf(60_000.0 / bpm))))
        return tick(nowMs)
    }

    private fun column(line: String, name: String) = line.split(';')[TickCsv.HEADER.indexOf(name)]

    @Test
    fun `Kopf - Spaltennamen eindeutig und ohne Trennzeichen`() {
        assertEquals(TickCsv.HEADER.size, TickCsv.HEADER.toSet().size)
        assertTrue(TickCsv.HEADER.none { ';' in it || ' ' in it })
        assertEquals(TickCsv.HEADER.size, TickCsv.headerLine.split(';').size)
    }

    @Test
    fun `Taktzeile - so viele Zellen wie der Kopf, Werte der Engine und der Hülle an ihrem Platz`() {
        val e = engine()
        e.start()
        repeat(5) { e.second() }
        val result = e.second(powerW = 152, bpm = 131)
        val line = TickCsv.row(
            nowMs, result,
            TickExtras(
                monoMs = 4711, lateMs = 3, command = "ERG 150", accepted = true, trainerLink = LinkState.CONNECTED, heartLink = LinkState.RECONNECTING,
                trainerRssi = -61, heartRssi = null, heartBatteryPct = 87, tabletBatteryPct = 64, heapMb = 42, storageProblem = false,
            ),
        )
        assertEquals(TickCsv.HEADER.size, line.split(';').size)
        assertFalse('\n' in line)
        assertEquals(nowMs.toString(), column(line, "zeit_ms"))
        assertEquals("4711", column(line, "mono_ms"))
        assertEquals("3", column(line, "takt_verzug_ms"))
        assertEquals("1", column(line, "aufgezeichnet"))
        assertEquals("152", column(line, "leistung_w"))
        assertEquals("131", column(line, "puls"))
        assertEquals("131", column(line, "puls_roh"))
        assertEquals("0", column(line, "puls_verworfen"))
        assertEquals("150", column(line, "soll_w"))
        assertEquals("ERG 150", column(line, "kommando"))
        assertEquals("1", column(line, "trainer_bestaetigt"))
        assertEquals("CONNECTED", column(line, "trainer_verbindung"))
        assertEquals("RECONNECTING", column(line, "gurt_verbindung"))
        assertEquals("-61", column(line, "trainer_rssi"))
        assertEquals("", column(line, "gurt_rssi"))
        assertEquals("87", column(line, "gurt_akku"))
        assertEquals("0", column(line, "speichern_gestoert"))
        assertEquals("0", column(line, "gurt_alter_ms"))
        assertEquals("0", column(line, "trainer_alter_ms"))
        assertEquals(String.format(java.util.Locale.ROOT, "%.1f", 60_000.0 / 131), column(line, "rr_ms"))
    }

    @Test
    fun `Taktzeile - ohne Gurt bleiben die Pulsspalten leer, das Alter der Trainerdaten wächst`() {
        val e = engine()
        e.start()
        repeat(3) { e.second(bpm = null) }
        nowMs += 1000
        val result = e.tick(nowMs) // Trainer liefert in dieser Sekunde nichts
        val line = TickCsv.row(nowMs, result, TickExtras(monoMs = 1, lateMs = 0))
        assertEquals(TickCsv.HEADER.size, line.split(';').size)
        assertEquals("", column(line, "puls"))
        assertEquals("", column(line, "puls_roh"))
        assertEquals("", column(line, "gurt_alter_ms"))
        assertEquals("1000", column(line, "trainer_alter_ms"))
        assertEquals("", column(line, "rr_ms"))
        assertEquals("", column(line, "kommando"))
        assertNull(result.probe.rawHeartRate)
    }

    @Test
    fun `Zellen - Wahrheitswerte als 1 und 0, Trenn- und Zeilenzeichen entschärft`() {
        assertEquals("", TickCsv.cell(null))
        assertEquals("1", TickCsv.cell(true))
        assertEquals("0", TickCsv.cell(false))
        assertEquals("a,b c d", TickCsv.cell("a;b\nc\rd"))
        assertEquals("12", TickCsv.cell(12))
    }

    @Test
    fun `Rohpakete - geschrieben und wieder gelesen, bitgleich und in Reihenfolge`() {
        val out = ByteArrayOutputStream()
        out.write(RawPacketLog.MAGIC)
        val first = byteArrayOf(0x10, 0x96.toByte(), 0x9A.toByte(), 0x01)
        val second = ByteArray(229) { (it * 7).toByte() }
        RawPacketLog.write(out, 1_797_000_000_123L, RawPacketLog.SOURCE_HEART, BleUuids.HRS_MEASUREMENT, first)
        RawPacketLog.write(out, 1_797_000_000_456L, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_INDOOR_BIKE_DATA, second)
        RawPacketLog.write(out, 1_797_000_000_789L, RawPacketLog.SOURCE_HEART, BleUuids.PMD_DATA, ByteArray(0))

        val packets = RawPacketLog.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(3, packets.size)
        assertEquals(1_797_000_000_123L, packets[0].timeMs)
        assertEquals(RawPacketLog.SOURCE_HEART, packets[0].source)
        assertEquals(BleUuids.HRS_MEASUREMENT, packets[0].characteristic)
        assertArrayEquals(first, packets[0].value)
        assertEquals(RawPacketLog.SOURCE_TRAINER, packets[1].source)
        assertEquals(BleUuids.FTMS_INDOOR_BIKE_DATA, packets[1].characteristic)
        assertArrayEquals(second, packets[1].value)
        assertEquals(0, packets[2].value.size)
    }

    @Test
    fun `Rohpakete - ein abgeschnittenes Ende (Absturz mitten im Schreiben) kostet nur das letzte Paket`() {
        val out = ByteArrayOutputStream()
        out.write(RawPacketLog.MAGIC)
        RawPacketLog.write(out, 1L, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_INDOOR_BIKE_DATA, byteArrayOf(1, 2, 3))
        RawPacketLog.write(out, 2L, RawPacketLog.SOURCE_TRAINER, BleUuids.FTMS_INDOOR_BIKE_DATA, byteArrayOf(4, 5, 6, 7))
        val whole = out.toByteArray()
        for (cut in 1..(27 + 3)) { // mitten im Kopf und mitten in den Daten des zweiten Pakets
            val packets = RawPacketLog.read(ByteArrayInputStream(whole.copyOf(whole.size - cut)))
            assertEquals("um $cut Byte gekürzt", 1, packets.size)
            assertArrayEquals(byteArrayOf(1, 2, 3), packets[0].value)
        }
        assertTrue(RawPacketLog.read(ByteArrayInputStream(RawPacketLog.MAGIC)).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `Rohpakete - fremde Datei wird abgelehnt`() {
        RawPacketLog.read(ByteArrayInputStream("zeit_ms;art;text\n".toByteArray()))
    }
}
