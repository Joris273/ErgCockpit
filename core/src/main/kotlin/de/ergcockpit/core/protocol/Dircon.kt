package de.ergcockpit.core.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/** Eine DIRCON-Nachricht: 6 Byte Kopf (Version, Kennung, Folgenummer, Antwortcode, Länge) + Nutzdaten. */
class DirconMessage(
    val identifier: Int,
    val sequence: Int,
    val responseCode: Int,
    val payload: ByteArray,
) {
    val isSuccess: Boolean get() = responseCode == DirconCodec.RESPONSE_SUCCESS
}

data class DirconCharacteristic(val uuid: UUID, val properties: Int) {
    val canRead: Boolean get() = properties and DirconCodec.PROP_READ != 0
    val canWrite: Boolean get() = properties and DirconCodec.PROP_WRITE != 0
    val canNotify: Boolean get() = properties and DirconCodec.PROP_NOTIFY != 0
}

class DirconException(message: String) : IOException(message)

/**
 * Kodierung des Wahoo-Direct-Connect-Protokolls (GATT über TCP, Port 36866,
 * mDNS-Dienst `_wahoo-fitness-tnp._tcp`).
 *
 * Das Protokoll ist von Wahoo nicht veröffentlicht; die Struktur folgt offenen Nachbauten.
 * UUIDs stehen immer als volle 128 Bit in kanonischer Reihenfolge im Paket, die Länge ist
 * Big Endian.
 */
object DirconCodec {
    const val SERVICE_TYPE = "_wahoo-fitness-tnp._tcp"
    const val DEFAULT_PORT = 36866
    const val HEADER_LENGTH = 6
    const val VERSION = 1

    const val MSG_DISCOVER_SERVICES = 0x01
    const val MSG_DISCOVER_CHARACTERISTICS = 0x02
    const val MSG_READ_CHARACTERISTIC = 0x03
    const val MSG_WRITE_CHARACTERISTIC = 0x04
    const val MSG_ENABLE_NOTIFICATIONS = 0x05
    const val MSG_NOTIFICATION = 0x06

    const val RESPONSE_SUCCESS = 0x00

    const val PROP_READ = 0x01
    const val PROP_WRITE = 0x02
    const val PROP_NOTIFY = 0x04

    fun encode(message: DirconMessage): ByteArray {
        val out = ByteArray(HEADER_LENGTH + message.payload.size)
        out[0] = VERSION.toByte()
        out[1] = message.identifier.toByte()
        out[2] = message.sequence.toByte()
        out[3] = message.responseCode.toByte()
        out[4] = ((message.payload.size shr 8) and 0xFF).toByte()
        out[5] = (message.payload.size and 0xFF).toByte()
        message.payload.copyInto(out, HEADER_LENGTH)
        return out
    }

    fun uuidBytes(uuid: UUID): ByteArray {
        val out = ByteArray(16)
        for (i in 0 until 8) {
            out[i] = (uuid.mostSignificantBits ushr (8 * (7 - i))).toByte()
            out[8 + i] = (uuid.leastSignificantBits ushr (8 * (7 - i))).toByte()
        }
        return out
    }

    fun uuidFrom(bytes: ByteArray, offset: Int): UUID {
        var msb = 0L
        var lsb = 0L
        for (i in 0 until 8) {
            msb = (msb shl 8) or (bytes[offset + i].toLong() and 0xFF)
            lsb = (lsb shl 8) or (bytes[offset + 8 + i].toLong() and 0xFF)
        }
        return UUID(msb, lsb)
    }

    fun discoverServices(seq: Int) = DirconMessage(MSG_DISCOVER_SERVICES, seq, 0, ByteArray(0))

    fun discoverCharacteristics(seq: Int, service: UUID) =
        DirconMessage(MSG_DISCOVER_CHARACTERISTICS, seq, 0, uuidBytes(service))

    fun read(seq: Int, characteristic: UUID) = DirconMessage(MSG_READ_CHARACTERISTIC, seq, 0, uuidBytes(characteristic))

    fun write(seq: Int, characteristic: UUID, data: ByteArray) =
        DirconMessage(MSG_WRITE_CHARACTERISTIC, seq, 0, uuidBytes(characteristic) + data)

    fun enableNotifications(seq: Int, characteristic: UUID, enable: Boolean) =
        DirconMessage(MSG_ENABLE_NOTIFICATIONS, seq, 0, uuidBytes(characteristic) + byteArrayOf(if (enable) 1 else 0))

    /** Dienstliste aus der Antwort auf „Discover Services“. */
    fun parseServices(payload: ByteArray): List<UUID> = List(payload.size / 16) { uuidFrom(payload, it * 16) }

    /** Characteristics aus der Antwort auf „Discover Characteristics“ (Dienst-UUID + je 17 Byte). */
    fun parseCharacteristics(payload: ByteArray): List<DirconCharacteristic> {
        if (payload.size < 16) return emptyList()
        val count = (payload.size - 16) / 17
        return List(count) {
            val offset = 16 + it * 17
            DirconCharacteristic(uuidFrom(payload, offset), payload[offset + 16].toInt() and 0xFF)
        }
    }

    /** Characteristic-UUID und Wert aus Lese-Antwort oder Notification. */
    fun parseValue(payload: ByteArray): Pair<UUID, ByteArray>? {
        if (payload.size < 16) return null
        return uuidFrom(payload, 0) to payload.copyOfRange(16, payload.size)
    }
}

/**
 * Setzt den TCP-Bytestrom wieder zu Nachrichten zusammen. TCP kennt keine Paketgrenzen:
 * eine Nachricht kann in Stücken ankommen, mehrere können in einem Stück stecken.
 */
class DirconFrameReader {
    private var buffer = ByteArray(0)

    fun feed(data: ByteArray, length: Int = data.size): List<DirconMessage> {
        buffer += data.copyOfRange(0, length)
        val out = ArrayList<DirconMessage>()
        var pos = 0
        while (buffer.size - pos >= DirconCodec.HEADER_LENGTH) {
            val version = buffer[pos].toInt() and 0xFF
            if (version != DirconCodec.VERSION) {
                buffer = ByteArray(0)
                throw DirconException("unbekannte DIRCON-Version $version")
            }
            val len = ((buffer[pos + 4].toInt() and 0xFF) shl 8) or (buffer[pos + 5].toInt() and 0xFF)
            if (buffer.size - pos < DirconCodec.HEADER_LENGTH + len) break
            val start = pos + DirconCodec.HEADER_LENGTH
            out += DirconMessage(
                identifier = buffer[pos + 1].toInt() and 0xFF,
                sequence = buffer[pos + 2].toInt() and 0xFF,
                responseCode = buffer[pos + 3].toInt() and 0xFF,
                payload = buffer.copyOfRange(start, start + len),
            )
            pos = start + len
        }
        buffer = buffer.copyOfRange(pos, buffer.size)
        return out
    }
}

/**
 * DIRCON-Client: verbindet sich per TCP mit dem Trainer und bietet die GATT-Operationen an,
 * die sonst über BLE laufen. Anfragen werden einzeln nacheinander gestellt und über die
 * Folgenummer ihrer Antwort zugeordnet; Notifications kommen unaufgefordert mit Folgenummer 0.
 */
class DirconClient(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val requestTimeoutMs: Long = 4000,
) {
    private var socket: Socket? = null
    private var output: OutputStream? = null
    private var readerJob: Job? = null
    private val requestLock = Mutex()
    private var sequence = 0

    @Volatile
    private var pending: Pair<Int, CompletableDeferred<DirconMessage>>? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val _notifications = MutableSharedFlow<Pair<UUID, ByteArray>>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Notifications und Indications aller abonnierten Characteristics */
    val notifications: SharedFlow<Pair<UUID, ByteArray>> = _notifications

    suspend fun connect(host: String, port: Int = DirconCodec.DEFAULT_PORT, connectTimeoutMs: Int = 5000) {
        close()
        val s = withContext(io) {
            Socket().apply {
                tcpNoDelay = true
                keepAlive = true
                connect(InetSocketAddress(host, port), connectTimeoutMs)
            }
        }
        socket = s
        output = s.getOutputStream()
        _connected.value = true
        readerJob = scope.launch(io) { readLoop(s.getInputStream()) }
    }

    private fun readLoop(input: InputStream) {
        val frames = DirconFrameReader()
        val chunk = ByteArray(2048)
        try {
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                for (message in frames.feed(chunk, n)) dispatch(message)
            }
        } catch (_: IOException) {
            // Verbindung beendet; der Aufrufer sieht es an `connected` und verbindet neu.
        } finally {
            _connected.value = false
            pending?.second?.completeExceptionally(DirconException("Verbindung getrennt"))
            pending = null
        }
    }

    private fun dispatch(message: DirconMessage) {
        if (message.identifier == DirconCodec.MSG_NOTIFICATION) {
            DirconCodec.parseValue(message.payload)?.let { _notifications.tryEmit(it) }
            return
        }
        val waiting = pending
        if (waiting != null && waiting.first == message.sequence) {
            pending = null
            waiting.second.complete(message)
        }
    }

    private suspend fun request(build: (Int) -> DirconMessage): DirconMessage = requestLock.withLock {
        val out = output ?: throw DirconException("nicht verbunden")
        // Folgenummer 0 ist den unaufgeforderten Notifications vorbehalten.
        sequence = if (sequence >= 255) 1 else sequence + 1
        val message = build(sequence)
        val deferred = CompletableDeferred<DirconMessage>()
        pending = sequence to deferred
        try {
            withContext(io) {
                out.write(DirconCodec.encode(message))
                out.flush()
            }
            val response = withTimeout(requestTimeoutMs) { deferred.await() }
            if (!response.isSuccess) {
                throw DirconException("Trainer meldet Fehler ${response.responseCode} auf Nachricht ${message.identifier}")
            }
            response
        } finally {
            if (pending?.second === deferred) pending = null
        }
    }

    suspend fun discoverServices(): List<UUID> =
        DirconCodec.parseServices(request { DirconCodec.discoverServices(it) }.payload)

    suspend fun discoverCharacteristics(service: UUID): List<DirconCharacteristic> =
        DirconCodec.parseCharacteristics(request { DirconCodec.discoverCharacteristics(it, service) }.payload)

    suspend fun read(characteristic: UUID): ByteArray =
        DirconCodec.parseValue(request { DirconCodec.read(it, characteristic) }.payload)?.second ?: ByteArray(0)

    suspend fun write(characteristic: UUID, data: ByteArray) {
        request { DirconCodec.write(it, characteristic, data) }
    }

    suspend fun enableNotifications(characteristic: UUID, enable: Boolean = true) {
        request { DirconCodec.enableNotifications(it, characteristic, enable) }
    }

    fun close() {
        readerJob?.cancel()
        readerJob = null
        try {
            socket?.close()
        } catch (_: IOException) {
            // Beim Schließen ist ein Fehler ohne Belang.
        }
        socket = null
        output = null
        _connected.value = false
    }
}
