package de.ergcockpit.core.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

class DirconCodecTest {

    @Test
    fun `Kopf und Nutzdaten byte-genau`() {
        assertArrayEquals(bytes(0x01, 0x01, 0x01, 0x00, 0x00, 0x00), DirconCodec.encode(DirconCodec.discoverServices(1)))

        val write = DirconCodec.encode(DirconCodec.write(7, BleUuids.FTMS_CONTROL_POINT, FtmsCodec.setTargetPower(210)))
        assertArrayEquals(
            bytes(
                0x01, 0x04, 0x07, 0x00, 0x00, 0x13, // Version, Schreiben, Folge 7, Code 0, Länge 19
                0x00, 0x00, 0x2A, 0xD9, 0x00, 0x00, 0x10, 0x00, 0x80, 0x00, 0x00, 0x80, 0x5F, 0x9B, 0x34, 0xFB,
                0x05, 0xD2, 0x00,
            ),
            write,
        )
        val enable = DirconCodec.encode(DirconCodec.enableNotifications(2, BleUuids.FTMS_INDOOR_BIKE_DATA, true))
        assertEquals(6 + 17, enable.size)
        assertEquals(0x05, enable[1].toInt())
        assertEquals(1, enable.last().toInt())
    }

    @Test
    fun `UUID hin und zurueck, auch herstellerspezifisch`() {
        for (uuid in listOf(BleUuids.FTMS_SERVICE, BleUuids.PMD_SERVICE, UUID.randomUUID())) {
            assertEquals(uuid, DirconCodec.uuidFrom(DirconCodec.uuidBytes(uuid), 0))
        }
    }

    @Test
    fun `Antworten zerlegen`() {
        val services = DirconCodec.uuidBytes(BleUuids.FTMS_SERVICE) + DirconCodec.uuidBytes(BleUuids.CPS_SERVICE)
        assertEquals(listOf(BleUuids.FTMS_SERVICE, BleUuids.CPS_SERVICE), DirconCodec.parseServices(services))

        val chars = DirconCodec.uuidBytes(BleUuids.FTMS_SERVICE) +
            DirconCodec.uuidBytes(BleUuids.FTMS_INDOOR_BIKE_DATA) + bytes(0x04) +
            DirconCodec.uuidBytes(BleUuids.FTMS_CONTROL_POINT) + bytes(0x06) +
            DirconCodec.uuidBytes(BleUuids.FTMS_FEATURE) + bytes(0x01)
        val parsed = DirconCodec.parseCharacteristics(chars)
        assertEquals(3, parsed.size)
        assertTrue(parsed[0].canNotify && !parsed[0].canWrite)
        assertTrue(parsed[1].canWrite && parsed[1].canNotify)
        assertTrue(parsed[2].canRead)

        val (uuid, value) = DirconCodec.parseValue(DirconCodec.uuidBytes(BleUuids.FTMS_INDOOR_BIKE_DATA) + bytes(0x44, 0x00))!!
        assertEquals(BleUuids.FTMS_INDOOR_BIKE_DATA, uuid)
        assertArrayEquals(bytes(0x44, 0x00), value)
    }

    @Test
    fun `Bytestrom - zerstueckelt und gebuendelt`() {
        val a = DirconCodec.encode(DirconMessage(DirconCodec.MSG_NOTIFICATION, 0, 0, DirconCodec.uuidBytes(BleUuids.FTMS_STATUS) + bytes(0x04)))
        val b = DirconCodec.encode(DirconMessage(DirconCodec.MSG_WRITE_CHARACTERISTIC, 9, 0, DirconCodec.uuidBytes(BleUuids.FTMS_CONTROL_POINT)))
        val stream = a + b + a

        val bundled = DirconFrameReader().feed(stream)
        assertEquals(listOf(0x06, 0x04, 0x06), bundled.map { it.identifier })
        assertEquals(9, bundled[1].sequence)

        val reader = DirconFrameReader()
        val pieces = ArrayList<DirconMessage>()
        for (byte in stream) pieces += reader.feed(byteArrayOf(byte))
        assertEquals(3, pieces.size)
        assertArrayEquals(bundled[0].payload, pieces[0].payload)

        try {
            DirconFrameReader().feed(bytes(0x09, 0x01, 0x00, 0x00, 0x00, 0x00))
            fail("unbekannte Version hätte scheitern müssen")
        } catch (e: DirconException) {
            assertTrue(e.message!!.contains("Version"))
        }
    }
}

/** Kleiner DIRCON-Server, der sich wie ein Trainer mit FTMS verhält. */
private class FakeTrainerServer(private val dribble: Boolean) : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val written = ArrayList<ByteArray>()
    val enabled = ArrayList<UUID>()
    @Volatile private var client: Socket? = null

    private val worker = thread(isDaemon = true) {
        try {
            val socket = server.accept()
            client = socket
            val input = socket.getInputStream()
            val frames = DirconFrameReader()
            val chunk = ByteArray(512)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                for (m in frames.feed(chunk, n)) handle(socket, m)
            }
        } catch (_: Exception) {
            // Test beendet die Verbindung
        }
    }

    private fun send(socket: Socket, message: DirconMessage) {
        val data = DirconCodec.encode(message)
        val out = socket.getOutputStream()
        if (dribble) {
            for (b in data) { out.write(b.toInt()); out.flush() }
        } else {
            out.write(data); out.flush()
        }
    }

    private fun handle(socket: Socket, m: DirconMessage) {
        fun reply(payload: ByteArray, code: Int = 0) = send(socket, DirconMessage(m.identifier, m.sequence, code, payload))
        when (m.identifier) {
            DirconCodec.MSG_DISCOVER_SERVICES -> reply(DirconCodec.uuidBytes(BleUuids.FTMS_SERVICE) + DirconCodec.uuidBytes(BleUuids.CPS_SERVICE))
            DirconCodec.MSG_DISCOVER_CHARACTERISTICS -> {
                val service = DirconCodec.uuidFrom(m.payload, 0)
                if (service != BleUuids.FTMS_SERVICE) return reply(ByteArray(0), code = 3)
                reply(
                    m.payload +
                        DirconCodec.uuidBytes(BleUuids.FTMS_INDOOR_BIKE_DATA) + bytes(0x04) +
                        DirconCodec.uuidBytes(BleUuids.FTMS_CONTROL_POINT) + bytes(0x06) +
                        DirconCodec.uuidBytes(BleUuids.FTMS_FEATURE) + bytes(0x01),
                )
            }
            DirconCodec.MSG_READ_CHARACTERISTIC ->
                reply(m.payload + bytes(0x02, 0x40, 0x00, 0x00, 0x08, 0x20, 0x00, 0x00))
            DirconCodec.MSG_ENABLE_NOTIFICATIONS -> {
                synchronized(enabled) { enabled.add(DirconCodec.uuidFrom(m.payload, 0)) }
                reply(m.payload.copyOfRange(0, 16))
            }
            DirconCodec.MSG_WRITE_CHARACTERISTIC -> {
                val data = m.payload.copyOfRange(16, m.payload.size)
                synchronized(written) { written.add(data) }
                reply(m.payload.copyOfRange(0, 16))
                // Indication des Control Point und direkt danach ein Datenpaket – gebündelt
                val cp = DirconMessage(DirconCodec.MSG_NOTIFICATION, 0, 0,
                    DirconCodec.uuidBytes(BleUuids.FTMS_CONTROL_POINT) + bytes(0x80, data[0].toInt(), 0x01))
                val bike = DirconMessage(DirconCodec.MSG_NOTIFICATION, 0, 0,
                    DirconCodec.uuidBytes(BleUuids.FTMS_INDOOR_BIKE_DATA) + bytes(0x44, 0x00, 0xB8, 0x0B, 0xB4, 0x00, 0xD2, 0x00))
                val out = socket.getOutputStream()
                out.write(DirconCodec.encode(cp) + DirconCodec.encode(bike))
                out.flush()
            }
        }
    }

    fun dropClient() {
        client?.close()
    }

    override fun close() {
        client?.close()
        server.close()
        worker.join(1000)
    }
}

class DirconClientTest {

    private fun session(dribble: Boolean) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        FakeTrainerServer(dribble).use { server ->
            val client = DirconClient(scope)
            try {
                withTimeout(15_000) {
                    client.connect("127.0.0.1", server.port)
                    assertTrue(client.connected.value)

                    assertEquals(listOf(BleUuids.FTMS_SERVICE, BleUuids.CPS_SERVICE), client.discoverServices())
                    val chars = client.discoverCharacteristics(BleUuids.FTMS_SERVICE)
                    assertEquals(3, chars.size)
                    assertTrue(chars.first { it.uuid == BleUuids.FTMS_CONTROL_POINT }.canWrite)
                    assertTrue(FtmsCodec.parseFeatures(client.read(BleUuids.FTMS_FEATURE))!!.supportsPowerTarget)

                    client.enableNotifications(BleUuids.FTMS_CONTROL_POINT)
                    client.enableNotifications(BleUuids.FTMS_INDOOR_BIKE_DATA)
                    assertEquals(listOf(BleUuids.FTMS_CONTROL_POINT, BleUuids.FTMS_INDOOR_BIKE_DATA), server.enabled.toList())

                    // UNDISPATCHED: das Abonnement steht sicher, bevor geschrieben wird
                    val incoming = async(start = CoroutineStart.UNDISPATCHED) { client.notifications.take(2).toList() }
                    client.write(BleUuids.FTMS_CONTROL_POINT, FtmsCodec.setTargetPower(210))
                    val (first, second) = incoming.await()

                    assertEquals(BleUuids.FTMS_CONTROL_POINT, first.first)
                    val response = FtmsCodec.parseControlPointResponse(first.second)!!
                    assertTrue(response.success)
                    assertEquals(FtmsCodec.OP_SET_TARGET_POWER, response.requestOpcode)
                    assertEquals(BleUuids.FTMS_INDOOR_BIKE_DATA, second.first)
                    assertEquals(210, FtmsCodec.parseIndoorBikeData(second.second)!!.powerW)
                    assertArrayEquals(bytes(0x05, 0xD2, 0x00), server.written.single())

                    // Fehlercode des Trainers wird zur Ausnahme
                    try {
                        client.discoverCharacteristics(BleUuids.HRS_SERVICE)
                        fail("Fehlercode hätte eine Ausnahme auslösen müssen")
                    } catch (e: DirconException) {
                        assertTrue(e.message!!.contains("Fehler 3"))
                    }

                    // Verbindungsabbruch wird sichtbar
                    server.dropClient()
                    client.connected.first { !it }
                    assertFalse(client.connected.value)
                }
            } finally {
                client.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `vollstaendiger Ablauf gegen einen nachgebildeten Trainer`() = session(dribble = false)

    @Test
    fun `derselbe Ablauf, wenn der Trainer jedes Byte einzeln sendet`() = session(dribble = true)
}
