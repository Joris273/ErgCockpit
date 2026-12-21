package de.ergcockpit.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

class FtmsCodecTest {

    @Test
    fun `Indoor Bike Data mit Geschwindigkeit, Trittfrequenz und Leistung`() {
        // Flags 0x0044: Bit 2 (Trittfrequenz) und Bit 6 (Leistung); Bit 0 = 0 → Geschwindigkeit enthalten
        val d = FtmsCodec.parseIndoorBikeData(bytes(0x44, 0x00, 0xB8, 0x0B, 0xB4, 0x00, 0xFA, 0x00))!!
        assertEquals(30.0, d.speedKmh!!, 1e-9) // 3000 · 0,01 km/h
        assertEquals(90.0, d.cadenceRpm!!, 1e-9) // 180 · 0,5 rpm
        assertEquals(250, d.powerW)
        assertNull(d.heartRateBpm)
        assertNull(d.totalDistanceM)
    }

    @Test
    fun `Indoor Bike Data mit allen Feldern`() {
        val packet = bytes(
            0xFF, 0x1F, // alle Felder, Bit 0 gesetzt → keine Momentangeschwindigkeit
            0x10, 0x0E, // mittlere Geschwindigkeit 36,00 km/h
            0xAA, 0x00, // Trittfrequenz 85 rpm
            0xA8, 0x00, // mittlere Trittfrequenz 84 rpm
            0x40, 0xE2, 0x01, // Distanz 123456 m
            0x0A, 0x00, // Widerstandsstufe 10
            0x2C, 0x01, // Leistung 300 W
            0x18, 0x01, // mittlere Leistung 280 W
            0xF4, 0x01, 0x58, 0x02, 0x0A, // Energie 500 kcal, 600 kcal/h, 10 kcal/min
            0x96, // HF 150
            0x55, // MET 8,5
            0x10, 0x0E, // verstrichen 3600 s
            0x58, 0x02, // verbleibend 600 s
        )
        val d = FtmsCodec.parseIndoorBikeData(packet)!!
        assertNull(d.speedKmh)
        assertEquals(36.0, d.avgSpeedKmh!!, 1e-9)
        assertEquals(85.0, d.cadenceRpm!!, 1e-9)
        assertEquals(84.0, d.avgCadenceRpm!!, 1e-9)
        assertEquals(123456, d.totalDistanceM)
        assertEquals(10, d.resistanceLevel)
        assertEquals(300, d.powerW)
        assertEquals(280, d.avgPowerW)
        assertEquals(500, d.totalEnergyKcal)
        assertEquals(150, d.heartRateBpm)
        assertEquals(8.5, d.metabolicEquivalent!!, 1e-9)
        assertEquals(3600, d.elapsedTimeS)
        assertEquals(600, d.remainingTimeS)
    }

    @Test
    fun `negative Leistung und abgeschnittene Pakete`() {
        val negative = FtmsCodec.parseIndoorBikeData(bytes(0x41, 0x00, 0xFB, 0xFF))!!
        assertEquals(-5, negative.powerW)
        assertNull("Paket kürzer als die Flags ankündigen", FtmsCodec.parseIndoorBikeData(bytes(0x44, 0x00, 0xB8, 0x0B, 0xB4)))
        assertNull(FtmsCodec.parseIndoorBikeData(bytes(0x44)))
    }

    @Test
    fun `Control-Point-Kommandos`() {
        assertArrayEquals(bytes(0x00), FtmsCodec.requestControl())
        assertArrayEquals(bytes(0x01), FtmsCodec.reset())
        assertArrayEquals(bytes(0x07), FtmsCodec.startOrResume())
        assertArrayEquals(bytes(0x08, 0x02), FtmsCodec.stopOrPause(pause = true))
        assertArrayEquals(bytes(0x08, 0x01), FtmsCodec.stopOrPause(pause = false))
        assertArrayEquals(bytes(0x05, 0xD2, 0x00), FtmsCodec.setTargetPower(210))
        assertArrayEquals(bytes(0x05, 0x2C, 0x01), FtmsCodec.setTargetPower(300))
        assertArrayEquals("negative Vorgaben werden auf 0 begrenzt", bytes(0x05, 0x00, 0x00), FtmsCodec.setTargetPower(-20))
    }

    @Test
    fun `Simulationsparameter`() {
        // Wind 0, Steigung 2,5 %, Crr 0,0040, Cw 0,51 kg/m
        assertArrayEquals(
            bytes(0x11, 0x00, 0x00, 0xFA, 0x00, 0x28, 0x33),
            FtmsCodec.setSimulation(0.0, 2.5, 0.0040, 0.51),
        )
        // Rückenwind −2 m/s, Gefälle −1 %
        assertArrayEquals(
            bytes(0x11, 0x30, 0xF8, 0x9C, 0xFF, 0x28, 0x33),
            FtmsCodec.setSimulation(-2.0, -1.0, 0.0040, 0.51),
        )
    }

    @Test
    fun `Control-Point-Antwort`() {
        val ok = FtmsCodec.parseControlPointResponse(bytes(0x80, 0x05, 0x01))!!
        assertEquals(FtmsCodec.OP_SET_TARGET_POWER, ok.requestOpcode)
        assertTrue(ok.success)
        val denied = FtmsCodec.parseControlPointResponse(bytes(0x80, 0x05, 0x05))!!
        assertFalse(denied.success)
        assertEquals("Steuerung nicht erlaubt", denied.resultText)
        assertNull(FtmsCodec.parseControlPointResponse(bytes(0x05, 0x01, 0x01)))
        assertNull(FtmsCodec.parseControlPointResponse(bytes(0x80, 0x05)))
    }

    @Test
    fun `Feature, Leistungsbereich und Status`() {
        // Zielvorgaben: Bit 3 (Leistung) und Bit 13 (Simulation) gesetzt, Bit 2 (Widerstand) nicht
        val features = FtmsCodec.parseFeatures(bytes(0x02, 0x40, 0x00, 0x00, 0x08, 0x20, 0x00, 0x00))!!
        assertTrue(features.supportsPowerTarget)
        assertTrue(features.supportsSimulation)
        assertFalse(features.supportsResistanceTarget)
        assertTrue(features.reportsCadence)
        assertTrue(features.reportsPower)

        assertEquals(PowerRange(0, 2500, 1), FtmsCodec.parsePowerRange(bytes(0x00, 0x00, 0xC4, 0x09, 0x01, 0x00)))
        assertEquals(FtmsStatus.TargetPowerChanged(210), FtmsCodec.parseStatus(bytes(0x08, 0xD2, 0x00)))
        assertEquals(FtmsStatus.StartedOrResumed, FtmsCodec.parseStatus(bytes(0x04)))
        assertEquals(FtmsStatus.StoppedOrPaused, FtmsCodec.parseStatus(bytes(0x02, 0x02)))
        assertEquals(FtmsStatus.ControlPermissionLost, FtmsCodec.parseStatus(bytes(0xFF)))
        assertEquals(FtmsStatus.Other(0x12), FtmsCodec.parseStatus(bytes(0x12, 0x00)))
    }

    @Test
    fun `Cycling Power mit Kurbeldaten und Ueberlauf`() {
        // Flags 0x0020: Kurbeldaten; Leistung 230 W, 1000 Umdrehungen, Zeit 2048
        val a = CyclingPowerCodec.parseMeasurement(bytes(0x20, 0x00, 0xE6, 0x00, 0xE8, 0x03, 0x00, 0x08))!!
        assertEquals(230, a.powerW)
        assertEquals(1000, a.crankRevolutions)
        // eine Sekunde später (1024 Ticks), 1,5 Umdrehungen später ist nicht darstellbar → 2 in 1365 Ticks
        val b = CyclingPowerCodec.parseMeasurement(bytes(0x20, 0x00, 0xE6, 0x00, 0xEA, 0x03, 0x55, 0x0D))!!
        assertEquals(90.0, CyclingPowerCodec.cadenceRpm(a, b)!!, 0.1)
        assertNull("kein neues Kurbelereignis", CyclingPowerCodec.cadenceRpm(b, b))

        val beforeWrap = CyclingPowerMeasurement(200, crankRevolutions = 65535, crankEventTime = 65000)
        val afterWrap = CyclingPowerMeasurement(200, crankRevolutions = 1, crankEventTime = 65000 + 1365 - 65536)
        assertEquals(90.0, CyclingPowerCodec.cadenceRpm(beforeWrap, afterWrap)!!, 0.1)

        // Mit Pedalbalance und Radumdrehungen davor
        val full = CyclingPowerCodec.parseMeasurement(
            bytes(0x31, 0x00, 0x64, 0x00, 0x32, 0x01, 0x00, 0x00, 0x00, 0x10, 0x00, 0x05, 0x00, 0x00, 0x04),
        )!!
        assertEquals(100, full.powerW)
        assertEquals(5, full.crankRevolutions)
        assertEquals(1024, full.crankEventTime)
        assertEquals(150, CyclingPowerCodec.parseMeasurement(bytes(0x00, 0x00, 0x96, 0x00))!!.powerW)
    }
}

class HeartRateCodecTest {

    @Test
    fun `HF als uint8 mit mehreren R-R-Intervallen`() {
        // Flags 0x16: Kontakt unterstützt + erkannt, R-R enthalten
        val m = HeartRateCodec.parse(bytes(0x16, 0x8C, 0x00, 0x04, 0xAE, 0x01, 0x9A, 0x01))!!
        assertEquals(140, m.bpm)
        assertEquals(true, m.contactDetected)
        assertEquals(3, m.rrMs.size)
        assertEquals(1000.0, m.rrMs[0], 1e-9) // 1024 · 1/1024 s
        assertEquals(430 * 1000.0 / 1024.0, m.rrMs[1], 1e-9)
        assertEquals(410 * 1000.0 / 1024.0, m.rrMs[2], 1e-9)
        assertNull(m.energyExpendedKj)
    }

    @Test
    fun `HF als uint16 mit Energie und ohne Kontakt`() {
        // Flags 0x1D: uint16, Kontakt unterstützt aber nicht erkannt, Energie, R-R
        val m = HeartRateCodec.parse(bytes(0x1D, 0x2C, 0x01, 0x10, 0x27, 0x00, 0x02))!!
        assertEquals(300, m.bpm)
        assertEquals(false, m.contactDetected)
        assertEquals(10000, m.energyExpendedKj)
        assertEquals(listOf(500.0), m.rrMs)
    }

    @Test
    fun `ohne R-R und ohne Kontakt-Unterstuetzung`() {
        val m = HeartRateCodec.parse(bytes(0x00, 0x48))!!
        assertEquals(72, m.bpm)
        assertNull(m.contactDetected)
        assertTrue(m.rrMs.isEmpty())
        // ungerades Restbyte wird nicht als Intervall gelesen
        assertEquals(1, HeartRateCodec.parse(bytes(0x10, 0x48, 0x00, 0x02, 0x07))!!.rrMs.size)
        assertNull(HeartRateCodec.parse(bytes(0x10)))
        assertNull(HeartRateCodec.parse(bytes(0x01, 0x48)))
    }
}

class PolarPmdCodecTest {

    @Test
    fun `Startkommando fuer 130 Hz und 14 Bit`() {
        assertArrayEquals(bytes(0x02, 0x00, 0x00, 0x01, 0x82, 0x00, 0x01, 0x01, 0x0E, 0x00), PolarPmdCodec.startEcg())
        assertArrayEquals(bytes(0x03, 0x00), PolarPmdCodec.stopEcg())
        assertArrayEquals(bytes(0x01, 0x00), PolarPmdCodec.requestEcgSettings())
    }

    @Test
    fun `EKG-Frame mit vorzeichenbehafteten 24-Bit-Samples`() {
        val frame = PolarPmdCodec.parseEcgFrame(
            bytes(
                0x00, // Messart EKG
                0x00, 0xE4, 0x0B, 0x54, 0x02, 0x00, 0x00, 0x00, // Zeitstempel 10 000 000 000 ns
                0x00, // Frame-Typ: unkomprimiert
                0x64, 0x00, 0x00, // +100 µV
                0x9C, 0xFF, 0xFF, // −100 µV
                0xE8, 0x03, 0x00, // +1000 µV
                0x00, 0x00, 0x80, // kleinster Wert −8 388 608
                0xFF, 0xFF, 0x7F, // größter Wert +8 388 607
            ),
        )!!
        assertEquals(10_000_000_000L, frame.sensorTimestampNs)
        assertArrayEquals(intArrayOf(100, -100, 1000, -8_388_608, 8_388_607), frame.samplesUv)
    }

    @Test
    fun `typischer Frame mit 73 Samples und fremde Pakete`() {
        val packet = ByteArray(10 + 73 * 3)
        for (i in 0 until 73) {
            val v = i - 36
            packet[10 + i * 3] = (v and 0xFF).toByte()
            packet[11 + i * 3] = ((v shr 8) and 0xFF).toByte()
            packet[12 + i * 3] = ((v shr 16) and 0xFF).toByte()
        }
        val frame = PolarPmdCodec.parseEcgFrame(packet)!!
        assertEquals(73, frame.samplesUv.size)
        assertEquals(-36, frame.samplesUv.first())
        assertEquals(36, frame.samplesUv.last())

        assertNull("andere Messart (Beschleunigung)", PolarPmdCodec.parseEcgFrame(packet.copyOf().also { it[0] = 0x02 }))
        assertNull("komprimierter Frame", PolarPmdCodec.parseEcgFrame(packet.copyOf().also { it[9] = 0x80.toByte() }))
        assertNull(PolarPmdCodec.parseEcgFrame(bytes(0x00, 0x01)))
    }

    @Test
    fun `Control-Point-Antwort`() {
        val ok = PolarPmdCodec.parseControlResponse(bytes(0xF0, 0x02, 0x00, 0x00, 0x00))!!
        assertTrue(ok.success)
        assertEquals(0x02, ok.opcode)
        // Fehlercodes laut Polar BLE SDK (PmdControlPointResponseCode): 5 = ungültiger Parameter, 6 = läuft bereits
        val busy = PolarPmdCodec.parseControlResponse(bytes(0xF0, 0x02, 0x00, 0x06))!!
        assertFalse(busy.success)
        assertEquals("Messung läuft bereits", busy.errorText)
        assertEquals(PmdControlResponse.ALREADY_IN_STATE, busy.errorCode)
        val texts = (3..10).map { PolarPmdCodec.parseControlResponse(bytes(0xF0, 0x02, 0x00, it))!!.errorText }
        assertEquals(
            listOf(
                "Einstellung nicht unterstützt", "ungültige Länge", "ungültiger Parameter", "Messung läuft bereits",
                "ungültige Auflösung", "ungültige Abtastrate", "ungültiger Bereich", "ungültige MTU",
            ),
            texts,
        )
        assertNull(PolarPmdCodec.parseControlResponse(bytes(0x0F, 0x00, 0x00, 0x00)))
    }
}

class BleUuidsTest {
    @Test
    fun `16-Bit-Kennungen und Basis-UUID`() {
        assertEquals(UUID.fromString("00001826-0000-1000-8000-00805f9b34fb"), BleUuids.FTMS_SERVICE)
        assertEquals(0x2AD9, BleUuids.shortOf(BleUuids.FTMS_CONTROL_POINT))
        assertEquals(0x2A37, BleUuids.shortOf(BleUuids.HRS_MEASUREMENT))
        assertNull(BleUuids.shortOf(BleUuids.PMD_DATA))
    }
}
