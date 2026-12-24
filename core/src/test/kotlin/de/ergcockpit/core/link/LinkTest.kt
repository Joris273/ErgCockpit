package de.ergcockpit.core.link

import de.ergcockpit.core.engine.AccPacket
import de.ergcockpit.core.engine.EcgPacket
import de.ergcockpit.core.engine.HeartPacket
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.TrainerData
import de.ergcockpit.core.engine.Transport
import de.ergcockpit.core.protocol.BleUuids
import de.ergcockpit.core.protocol.PolarPmdCodec
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

private fun hex(b: ByteArray) = b.joinToString(" ") { String.format("%02X", it.toInt() and 0xFF) }

/** Ein Gerät aus Sicht des Links: feste Dienste, mitgeschriebene Schreibzugriffe, frei wählbare Antworten. */
internal class FakeTransport(private val services: Map<UUID, List<UUID>>) : GattTransport {
    override val connected = MutableStateFlow(false)
    override val notifications = MutableSharedFlow<Pair<UUID, ByteArray>>(extraBufferCapacity = 64)
    val writes = ArrayList<Pair<UUID, String>>()
    val subscriptions = ArrayList<UUID>()
    val values = HashMap<UUID, ByteArray>()
    var failOpen = false
    var closed = false

    /** Antwort des Geräts auf einen Schreibzugriff (Indication auf derselben Characteristic) */
    var respond: (UUID, ByteArray) -> ByteArray? = { _, _ -> null }

    override suspend fun open() {
        if (failOpen) throw IOException("nicht erreichbar")
        connected.value = true
    }

    override suspend fun characteristics(service: UUID) = services[service] ?: emptyList()

    override suspend fun read(service: UUID, characteristic: UUID) = values[characteristic] ?: throw IOException("nicht lesbar")

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray) {
        writes += characteristic to hex(value)
        respond(characteristic, value)?.let { notifications.tryEmit(characteristic to it) }
    }

    override suspend fun subscribe(service: UUID, characteristic: UUID) {
        subscriptions += characteristic
    }

    override fun close() {
        closed = true
        connected.value = false
    }

    fun notify(characteristic: UUID, value: ByteArray) = notifications.tryEmit(characteristic to value)
}

private val FTMS = mapOf(
    BleUuids.FTMS_SERVICE to listOf(
        BleUuids.FTMS_FEATURE, BleUuids.FTMS_INDOOR_BIKE_DATA, BleUuids.FTMS_CONTROL_POINT,
        BleUuids.FTMS_STATUS, BleUuids.FTMS_SUPPORTED_POWER_RANGE,
    ),
    BleUuids.CPS_SERVICE to listOf(BleUuids.CPS_MEASUREMENT),
)

internal fun ftmsDevice() = FakeTransport(FTMS).apply {
    values[BleUuids.FTMS_FEATURE] = bytes(0x02, 0x40, 0x00, 0x00, 0x0C, 0x20, 0x00, 0x00) // Kadenz, Leistung; Widerstand, Leistung, Simulation
    values[BleUuids.FTMS_SUPPORTED_POWER_RANGE] = bytes(0x00, 0x00, 0xD0, 0x07, 0x01, 0x00) // 0…2000 W
    respond = { uuid, value -> if (uuid == BleUuids.FTMS_CONTROL_POINT) bytes(0x80, value[0].toInt(), 0x01) else null }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LinkTest {

    private fun TestScope.trainer(devices: ArrayDeque<FakeTransport>, log: MutableList<String> = ArrayList()) = FtmsTrainerLink(
        scope = backgroundScope,
        name = "KICKR BIKE",
        transportKind = Transport.BLE,
        transportFactory = { devices.removeFirst() },
        clock = { testScheduler.currentTime },
        log = { log += it },
    )

    @Test
    fun `FTMS - Kontrolle anfordern, starten, Sollleistung setzen und bestaetigt bekommen`() = runTest {
        val device = ftmsDevice()
        val link = trainer(ArrayDeque(listOf(device)))
        val received = ArrayList<TrainerData>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { link.data.toList(received) }

        link.connect()
        runCurrent()
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertEquals(
            listOf(BleUuids.FTMS_INDOOR_BIKE_DATA, BleUuids.FTMS_CONTROL_POINT, BleUuids.FTMS_STATUS),
            device.subscriptions,
        )
        assertEquals(listOf("00", "07"), device.writes.map { it.second })
        assertTrue(link.info.value!!.supportsErg)
        assertEquals(2000, link.powerRange!!.maxW)
        assertTrue(link.features!!.supportsSimulation)

        assertTrue(link.setTargetPower(200))
        assertEquals("05 C8 00", device.writes.last().second)
        assertTrue("über den Bereich hinaus wird begrenzt", link.setTargetPower(2500))
        assertEquals("05 D0 07", device.writes.last().second)
        assertTrue(link.setSimulation(gradePct = 1.5, crr = 0.004, cwKgM = 0.2))
        assertEquals("11 00 00 96 00 28 14", device.writes.last().second)

        // Indoor Bike Data: Geschwindigkeit 30,00 km/h, Kadenz 90 rpm, Leistung 201 W
        device.notify(BleUuids.FTMS_INDOOR_BIKE_DATA, bytes(0x44, 0x00, 0xB8, 0x0B, 0xB4, 0x00, 0xC9, 0x00))
        runCurrent()
        assertEquals(listOf(TrainerData(0, 201, 90.0, 30.0)), received)
    }

    @Test
    fun `FTMS - verlorene Kontrolle wird zurueckgeholt, fehlende Antwort gilt als Fehlschlag`() = runTest {
        val device = ftmsDevice()
        val log = ArrayList<String>()
        val link = trainer(ArrayDeque(listOf(device)), log)
        link.connect()
        runCurrent()

        var refuseOnce = true
        device.respond = { _, value ->
            val op = value[0].toInt()
            if (op == 0x05 && refuseOnce) {
                refuseOnce = false
                bytes(0x80, 0x05, 0x05) // Control Not Permitted
            } else {
                bytes(0x80, op, 0x01)
            }
        }
        device.writes.clear()
        assertTrue(link.setTargetPower(150))
        assertEquals(listOf("05 96 00", "00", "07", "05 96 00"), device.writes.map { it.second })

        // Der Trainer meldet über den Status, dass ein anderes Gerät die Kontrolle übernommen hat
        device.notify(BleUuids.FTMS_STATUS, bytes(0xFF))
        runCurrent()
        device.writes.clear()
        assertTrue(link.setTargetPower(160))
        assertEquals(listOf("00", "07", "05 A0 00"), device.writes.map { it.second })

        device.respond = { _, value -> if (value[0].toInt() == 0x05) bytes(0x80, 0x05, 0x03) else bytes(0x80, value[0].toInt(), 0x01) }
        assertFalse("ungültiger Parameter", link.setTargetPower(170))
        assertTrue(log.any { it.contains("lehnt") })

        device.respond = { _, _ -> null }
        assertFalse("keine Bestätigung", link.setTargetPower(180))
    }

    @Test
    fun `Verbindungsabbruch - neu verbinden und letzten Sollwert erneut senden`() = runTest {
        val first = ftmsDevice()
        val unreachable = FakeTransport(FTMS).apply { failOpen = true }
        val second = ftmsDevice()
        val link = trainer(ArrayDeque(listOf(first, unreachable, second)))
        link.connect()
        runCurrent()
        assertTrue(link.setTargetPower(210))

        first.connected.value = false
        runCurrent()
        assertEquals(LinkState.RECONNECTING, link.state.value)
        assertTrue(first.closed)
        assertFalse("ohne Verbindung wird nichts gesendet", link.setTargetPower(215))

        advanceTimeBy(2100) // erster Versuch scheitert
        runCurrent()
        assertEquals(LinkState.RECONNECTING, link.state.value)
        advanceTimeBy(4100) // zweiter gelingt
        runCurrent()
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertEquals(listOf("00", "07", "05 D7 00"), second.writes.map { it.second })

        link.disconnect()
        runCurrent()
        assertEquals(LinkState.DISCONNECTED, link.state.value)
        assertTrue(second.closed)
    }

    @Test
    fun `Protokoll - dauerhaft nicht erreichbar steht einmal da, nicht bei jedem Versuch`() = runTest {
        val log = ArrayList<String>()
        var reason = "sendet nicht"
        var reachable = false
        val link = FtmsTrainerLink(
            scope = backgroundScope, name = "KICKR BIKE", transportKind = Transport.BLE,
            transportFactory = {
                if (reachable) ftmsDevice()
                else object : GattTransport by FakeTransport(FTMS) {
                    override suspend fun open() = throw IOException(reason)
                }
            },
            clock = { testScheduler.currentTime }, log = { log += it },
        )
        link.connect()
        advanceTimeBy(3_600_000)
        assertEquals("$log", 1, log.count { "sendet nicht" in it })

        // ein neuer Grund ist wieder eine Zeile wert
        reason = "Bluetooth ist ausgeschaltet"
        advanceTimeBy(60_000)
        assertEquals("$log", 1, log.count { "ausgeschaltet" in it })

        reachable = true
        advanceTimeBy(11_000)
        runCurrent()
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertTrue("$log", log.any { Regex("verbunden nach \\d+ Fehlversuchen").containsMatchIn(it) })
        link.disconnect()
    }

    @Test
    fun `Funkstille - verstummt das Geraet ohne Trennungsmeldung, wird neu verbunden`() = runTest {
        // So verhält sich Android, wenn Bluetooth abgeschaltet wird: kein Trennungs-Callback, nur Stille
        val first = ftmsDevice()
        val second = ftmsDevice()
        val log = ArrayList<String>()
        val link = FtmsTrainerLink(
            scope = backgroundScope, name = "KICKR BIKE", transportKind = Transport.BLE,
            transportFactory = ArrayDeque(listOf(first, second))::removeFirst,
            clock = { testScheduler.currentTime }, log = { log += it }, silenceTimeoutMs = 6000,
        )
        link.connect()
        runCurrent()
        assertTrue(link.setTargetPower(200))

        // Solange Daten kommen, bleibt die Verbindung stehen – auch über viele Prüffenster hinweg
        repeat(30) {
            advanceTimeBy(1000)
            first.notify(BleUuids.FTMS_INDOOR_BIKE_DATA, bytes(0x44, 0x00, 0x00, 0x00, 0xB4, 0x00, 0xC8, 0x00))
            runCurrent()
        }
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertFalse(first.closed)

        // Das Gerät verstummt, meldet aber keine Trennung
        advanceTimeBy(6_100)
        runCurrent()
        assertTrue("alte Verbindung wird geschlossen", first.closed)
        assertTrue(log.any { it.contains("keine Daten mehr") })
        advanceTimeBy(2100)
        runCurrent()
        assertEquals("Protokoll: $log", LinkState.CONNECTED, link.state.value)
        // der letzte Sollwert geht nach dem Wiederaufbau erneut hinaus
        assertEquals(listOf("00", "07", "05 C8 00"), second.writes.map { it.second })
    }

    @Test
    fun `K1 Freigabe - lehnt der Trainer die Simulation ab, folgt die niedrigste Sollleistung, sonst Reset`() = runTest {
        val device = ftmsDevice()
        val link = trainer(ArrayDeque(listOf(device)))
        link.connect()
        runCurrent()
        assertTrue(link.setTargetPower(300))

        // 0x11 wird mit „nicht unterstützt“ (0x02) beantwortet
        device.respond = { _, value ->
            val op = value[0].toInt()
            bytes(0x80, op, if (op == 0x11) 0x02 else 0x01)
        }
        device.writes.clear()
        assertTrue(link.release(crr = 0.004, cwKgM = 0.2))
        assertEquals(listOf("11 00 00 00 00 28 14", "05 00 00"), device.writes.map { it.second })

        // Auch die Sollleistung wird abgelehnt: Reset (0x01) als letzter Weg
        device.respond = { _, value ->
            val op = value[0].toInt()
            bytes(0x80, op, if (op == 0x11 || op == 0x05) 0x02 else 0x01)
        }
        device.writes.clear()
        assertTrue(link.release(crr = 0.004, cwKgM = 0.2))
        assertEquals(listOf("11 00 00 00 00 28 14", "05 00 00", "01"), device.writes.map { it.second })
    }

    @Test
    fun `K1 Freigabe - ohne Simulationsmodus laut Feature-Bits geht sofort die niedrigste Sollleistung hinaus`() = runTest {
        val device = ftmsDevice().apply {
            values[BleUuids.FTMS_FEATURE] = bytes(0x02, 0x40, 0x00, 0x00, 0x0C, 0x00, 0x00, 0x00) // ohne Simulation
        }
        val link = trainer(ArrayDeque(listOf(device)))
        link.connect()
        runCurrent()
        assertTrue(link.setTargetPower(300))
        device.writes.clear()
        assertTrue(link.release(crr = 0.004, cwKgM = 0.2))
        assertEquals(listOf("05 00 00"), device.writes.map { it.second })
    }

    @Test
    fun `K1 Notfreigabe - wartet nicht auf ein haengendes Kommando`() = runTest {
        val device = ftmsDevice()
        val link = trainer(ArrayDeque(listOf(device)))
        link.connect()
        runCurrent()
        // Der Trainer beantwortet 0x05 nicht: das Kommando hält die Sperre bis zum Antwort-Timeout (2,5 s)
        device.respond = { _, value -> if (value[0].toInt() == 0x05) null else bytes(0x80, value[0].toInt(), 0x01) }
        val hanging = backgroundScope.launch { link.setTargetPower(320) }
        advanceTimeBy(100)
        runCurrent()
        assertEquals("05 40 01", device.writes.last().second)

        link.abortPendingCommand()
        val released = kotlinx.coroutines.withTimeoutOrNull(800) { link.release(crr = 0.004, cwKgM = 0.2) }
        assertEquals(true, released)
        assertEquals("11 00 00 00 00 28 14", device.writes.last().second)
        hanging.join()
    }

    @Test
    fun `Verbindungsabbruch waehrend eines Kommandos - Aufrufer bekommt false statt eines Abbruchs`() = runTest {
        val first = ftmsDevice()
        val link = trainer(ArrayDeque(listOf(first, ftmsDevice())))
        link.connect()
        runCurrent()
        first.respond = { _, value -> if (value[0].toInt() == 0x05) null else bytes(0x80, value[0].toInt(), 0x01) }
        var outcome: Result<Boolean>? = null
        backgroundScope.launch { outcome = runCatching { link.setTargetPower(250) } }
        advanceTimeBy(100)
        runCurrent()
        first.connected.value = false
        runCurrent()
        assertEquals(Result.success(false), outcome)
    }

    @Test
    fun `ohne FTMS - Leistung und Kadenz aus dem Cycling Power Service, keine ERG-Steuerung`() = runTest {
        val device = FakeTransport(mapOf(BleUuids.CPS_SERVICE to listOf(BleUuids.CPS_MEASUREMENT)))
        val link = trainer(ArrayDeque(listOf(device)))
        val received = ArrayList<TrainerData>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { link.data.toList(received) }
        link.connect()
        runCurrent()
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertFalse(link.info.value!!.supportsErg)
        assertFalse(link.setTargetPower(200))
        assertTrue(device.writes.isEmpty())

        // Flags 0x0020 (Kurbelumdrehungen), 180 W, Umdrehungen 10 → 12 in 1024/1024 s = 120 rpm... hier 1,5 U/s = 90 rpm
        device.notify(BleUuids.CPS_MEASUREMENT, bytes(0x20, 0x00, 0xB4, 0x00, 0x0A, 0x00, 0x00, 0x04))
        device.notify(BleUuids.CPS_MEASUREMENT, bytes(0x20, 0x00, 0xB6, 0x00, 0x0D, 0x00, 0x00, 0x0C))
        runCurrent()
        assertEquals(2, received.size)
        assertEquals(180, received[0].powerW)
        assertNull(received[0].cadenceRpm)
        assertEquals(182, received[1].powerW)
        assertEquals(90.0, received[1].cadenceRpm!!, 0.01)
    }

    @Test
    fun `Geraet ohne passende Dienste wird nicht als verbunden gemeldet`() = runTest {
        val log = ArrayList<String>()
        val device = FakeTransport(emptyMap())
        val link = trainer(ArrayDeque(listOf(device, FakeTransport(emptyMap()))), log)
        link.connect()
        runCurrent()
        assertEquals(LinkState.CONNECTING, link.state.value)
        assertTrue(device.closed)
        assertTrue(log.single().contains("weder"))
        link.disconnect()
    }

    private fun heartDevice(withPmd: Boolean) = FakeTransport(
        buildMap {
            put(BleUuids.HRS_SERVICE, listOf(BleUuids.HRS_MEASUREMENT))
            put(BleUuids.BATTERY_SERVICE, listOf(BleUuids.BATTERY_LEVEL))
            if (withPmd) put(BleUuids.PMD_SERVICE, listOf(BleUuids.PMD_CONTROL_POINT, BleUuids.PMD_DATA))
        },
    ).apply {
        values[BleUuids.BATTERY_LEVEL] = bytes(87)
        respond = { uuid, value -> if (uuid == BleUuids.PMD_CONTROL_POINT) bytes(0xF0, value[0].toInt(), value[1].toInt(), 0x00, 0x00) else null }
    }

    @Test
    fun `Pulsgurt - Herzfrequenz mit allen R-R-Intervallen, EKG ueber PMD ein und aus`() = runTest {
        val device = heartDevice(withPmd = true)
        val link = GattHeartLink(backgroundScope, "Polar H10", { device }, clock = { testScheduler.currentTime })
        val beats = ArrayList<HeartPacket>()
        val ecg = ArrayList<EcgPacket>()
        val acc = ArrayList<AccPacket>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { link.packets.toList(beats) }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { link.ecg.toList(ecg) }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { link.acc.toList(acc) }

        link.connect()
        runCurrent()
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertEquals(87, link.info.value!!.batteryPct)
        assertTrue(link.ecgSupported.value)
        // ohne EKG-Wunsch startet nur die Beschleunigung (Atemfrequenz aus der Brustkorbbewegung)
        assertEquals(listOf(BleUuids.HRS_MEASUREMENT, BleUuids.PMD_CONTROL_POINT, BleUuids.PMD_DATA), device.subscriptions)
        assertEquals(listOf(hex(PolarPmdCodec.startAcc())), device.writes.map { it.second })
        assertTrue(link.accActive.value)
        assertFalse(link.ecgActive.value)

        // Beschleunigungs-Frame (Typ 2, 16 Bit) landet im eigenen Strom, nicht beim EKG
        device.notify(BleUuids.PMD_DATA, bytes(0x02, 1, 0, 0, 0, 0, 0, 0, 0, 0x01, 0x05, 0x00, 0xE8, 0x03, 0xFF, 0xFF))
        runCurrent()
        assertTrue(ecg.isEmpty())
        assertArrayEquals(intArrayOf(1000), acc.single().frame.yMg)

        // Flags 0x10: R-R vorhanden; 150 bpm; zwei Intervalle 410/1024 s und 408/1024 s
        device.notify(BleUuids.HRS_MEASUREMENT, bytes(0x10, 150, 0x9A, 0x01, 0x98, 0x01))
        runCurrent()
        assertEquals(150, beats.single().measurement.bpm)
        assertEquals(listOf(400.390625, 398.4375), beats.single().measurement.rrMs)

        link.setEcgEnabled(true)
        runCurrent()
        assertTrue(link.ecgActive.value)
        assertEquals(listOf(BleUuids.HRS_MEASUREMENT, BleUuids.PMD_CONTROL_POINT, BleUuids.PMD_DATA), device.subscriptions)
        assertEquals(hex(PolarPmdCodec.startEcg()), device.writes.last().second)

        // EKG-Frame: Typ 0, Zeitstempel 1 ns, unkomprimiert, Samples +1000 µV und −2 µV
        device.notify(BleUuids.PMD_DATA, bytes(0x00, 1, 0, 0, 0, 0, 0, 0, 0, 0x00, 0xE8, 0x03, 0x00, 0xFE, 0xFF, 0xFF))
        runCurrent()
        assertArrayEquals(intArrayOf(1000, -2), ecg.single().frame.samplesUv)

        link.setEcgEnabled(false)
        runCurrent()
        assertFalse(link.ecgActive.value)
        assertEquals(hex(PolarPmdCodec.stopEcg()), device.writes.last().second)
    }

    @Test
    fun `H2 Pulsgurt - Code 6 (laeuft bereits) gilt als gestartet, Code 5 (ungueltiger Parameter) nicht`() = runTest {
        for ((code, expected) in listOf(6 to true, 5 to false)) {
            val device = heartDevice(withPmd = true).apply {
                respond = { uuid, value ->
                    if (uuid == BleUuids.PMD_CONTROL_POINT) bytes(0xF0, value[0].toInt(), value[1].toInt(), code, 0x00) else null
                }
            }
            val link = GattHeartLink(backgroundScope, "Polar H10", { device })
            link.connect()
            runCurrent()
            assertEquals("Code $code", expected, link.accActive.value)
            link.disconnect()
        }
    }

    @Test
    fun `Pulsgurt - EKG startet nach einem Abbruch von selbst wieder, Gurt ohne PMD bleibt ohne EKG`() = runTest {
        val first = heartDevice(withPmd = true)
        val second = heartDevice(withPmd = true)
        val devices = ArrayDeque(listOf(first, second))
        val link = GattHeartLink(backgroundScope, "Polar H10", { devices.removeFirst() })
        link.setEcgEnabled(true)
        link.connect()
        runCurrent()
        assertTrue(link.ecgActive.value)

        first.connected.value = false
        runCurrent()
        assertFalse(link.ecgActive.value)
        assertEquals(LinkState.RECONNECTING, link.state.value)
        advanceTimeBy(2100)
        runCurrent()
        assertEquals(LinkState.CONNECTED, link.state.value)
        assertTrue(link.ecgActive.value)
        assertTrue(link.accActive.value)
        assertEquals(listOf(hex(PolarPmdCodec.startEcg()), hex(PolarPmdCodec.startAcc())), second.writes.map { it.second })
        link.disconnect()

        val plain = heartDevice(withPmd = false)
        val other = GattHeartLink(backgroundScope, "Brustgurt", { plain })
        other.setEcgEnabled(true)
        other.connect()
        runCurrent()
        assertEquals(LinkState.CONNECTED, other.state.value)
        assertFalse(other.ecgSupported.value)
        assertFalse(other.ecgActive.value)
        assertTrue(plain.writes.isEmpty())
    }

    @Test
    fun `Mitschnitt - jedes empfangene Paket erreicht die Diagnose unveraendert, ein Fehler dort stoert den Link nicht`() = runTest {
        val device = ftmsDevice()
        val traced = ArrayList<Pair<UUID, String>>()
        val link = FtmsTrainerLink(
            scope = backgroundScope, name = "KICKR BIKE", transportKind = Transport.BLE, transportFactory = { device },
            clock = { testScheduler.currentTime },
            trace = { uuid, value ->
                traced += uuid to hex(value)
                if (value.size == 8) throw IllegalStateException("Diagnose kaputt")
            },
        )
        val received = ArrayList<TrainerData>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { link.data.toList(received) }
        link.connect()
        runCurrent()
        // Antworten auf „Kontrolle anfordern“ und „Start“ sind schon Pakete des Geräts
        assertEquals(listOf(BleUuids.FTMS_CONTROL_POINT to "80 00 01", BleUuids.FTMS_CONTROL_POINT to "80 07 01"), traced)

        device.notify(BleUuids.FTMS_INDOOR_BIKE_DATA, bytes(0x44, 0x00, 0xB8, 0x0B, 0xB4, 0x00, 0xC9, 0x00))
        runCurrent()
        assertEquals(BleUuids.FTMS_INDOOR_BIKE_DATA to "44 00 B8 0B B4 00 C9 00", traced.last())
        assertEquals("trotz Ausnahme im Mitschnitt kommt der Messwert an", listOf(TrainerData(0, 201, 90.0, 30.0)), received)
        assertEquals(LinkState.CONNECTED, link.state.value)

        val strap = heartDevice(withPmd = true)
        val heartTraced = ArrayList<UUID>()
        val heart = GattHeartLink(backgroundScope, "Polar H10", { strap }, clock = { testScheduler.currentTime }, trace = { uuid, _ -> heartTraced += uuid })
        heart.connect()
        runCurrent()
        strap.notify(BleUuids.HRS_MEASUREMENT, bytes(0x10, 150, 0x9A, 0x01, 0x98, 0x01))
        strap.notify(BleUuids.PMD_DATA, bytes(0x02, 1, 0, 0, 0, 0, 0, 0, 0, 0x01, 0x05, 0x00, 0xE8, 0x03, 0xFF, 0xFF))
        runCurrent()
        assertEquals(listOf(BleUuids.PMD_CONTROL_POINT, BleUuids.HRS_MEASUREMENT, BleUuids.PMD_DATA), heartTraced)
    }
}
