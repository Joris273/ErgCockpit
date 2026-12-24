package de.ergcockpit.core.link

import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.protocol.DirconClient
import de.ergcockpit.core.protocol.DirconCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.math.min

/**
 * Eine GATT-Verbindung zu genau einem Gerät, unabhängig davon, ob sie über Bluetooth LE oder
 * über DIRCON (GATT über TCP) läuft. Jede Instanz wird genau einmal geöffnet und geschlossen;
 * für einen neuen Verbindungsversuch entsteht eine neue Instanz.
 */
interface GattTransport {
    /** `true` zwischen erfolgreichem [open] und dem Verlust der Verbindung */
    val connected: StateFlow<Boolean>

    /** Notifications und Indications aller abonnierten Characteristics */
    val notifications: SharedFlow<Pair<UUID, ByteArray>>

    /** Verbindet und ermittelt die Dienste. Wirft eine `IOException`, wenn das nicht gelingt. */
    suspend fun open()

    /** Characteristics eines Dienstes; leer, wenn das Gerät den Dienst nicht hat. */
    suspend fun characteristics(service: UUID): List<UUID>

    suspend fun read(service: UUID, characteristic: UUID): ByteArray

    suspend fun write(service: UUID, characteristic: UUID, value: ByteArray)

    /** Schaltet Notifications bzw. Indications ein, je nachdem, was die Characteristic anbietet. */
    suspend fun subscribe(service: UUID, characteristic: UUID)

    fun close()
}

/**
 * Gemeinsamer Verbindungsablauf der Geräte-Links: verbinden, einrichten, auf den Abbruch warten,
 * mit wachsender Pause neu versuchen. Die Aufzeichnung merkt davon nichts; sie sieht nur, dass
 * vorübergehend keine Werte kommen.
 *
 * Ein Abbruch wird auf zwei Wegen erkannt: Der Transport meldet ihn, oder es kommen [silenceTimeoutMs]
 * lang keine Notifications mehr. Der zweite Weg ist nötig, weil Android beim Abschalten von Bluetooth oder
 * bei einem Absturz des Bluetooth-Dienstes keinen Trennungs-Callback liefert – die Verbindung sähe sonst
 * für immer verbunden aus. `0` schaltet die Überwachung ab.
 */
abstract class GattLink(
    protected val scope: CoroutineScope,
    private val transportFactory: () -> GattTransport,
    private val retryDelayMs: Long,
    protected val log: (String) -> Unit,
    private val silenceTimeoutMs: Long = 0,
    /** bekommt jedes empfangene Paket unverändert (Diagnoseprotokoll); darf nicht blockieren und nichts werfen */
    private val trace: ((characteristic: UUID, value: ByteArray) -> Unit)? = null,
) {
    protected val linkState = MutableStateFlow(LinkState.DISCONNECTED)
    private var job: Job? = null

    /** Zähler der empfangenen Notifications, Grundlage der Funkstille-Erkennung */
    @Volatile
    private var received = 0L

    /** die offene, eingerichtete Verbindung oder `null` */
    @Volatile
    protected var transport: GattTransport? = null
        private set

    /** Dienste prüfen, Notifications abonnieren. Eine Ausnahme bricht den Versuch ab. */
    protected abstract suspend fun setup(t: GattTransport)

    /** Wird nach erfolgreichem [setup] aufgerufen, z. B. um den letzten Sollwert erneut zu senden. */
    protected open suspend fun onConnected(t: GattTransport) {}

    protected open fun onDisconnected() {}

    protected abstract fun onNotification(characteristic: UUID, value: ByteArray)

    fun connect() {
        if (job?.isActive == true) return
        val newJob = scope.launch(start = CoroutineStart.LAZY) {
            var everConnected = false
            var failures = 0
            var loggedReason: String? = null
            while (isActive) {
                linkState.value = if (everConnected) LinkState.RECONNECTING else LinkState.CONNECTING
                val t = transportFactory()
                try {
                    t.open()
                    coroutineScope {
                        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                            t.notifications.collect { (uuid, value) ->
                                received++
                                trace?.let { runCatching { it(uuid, value) } }
                                onNotification(uuid, value)
                            }
                        }
                        setup(t)
                        transport = t
                        linkState.value = LinkState.CONNECTED
                        val attempts = if (failures > 1) " nach $failures Fehlversuchen" else ""
                        if (everConnected) log("wieder verbunden$attempts") else if (failures > 1) log("verbunden$attempts")
                        everConnected = true
                        failures = 0
                        loggedReason = null
                        onConnected(t)
                        val silent = awaitLoss(t)
                        collector.cancel()
                        log(if (silent) "keine Daten mehr vom Gerät, Verbindung wird neu aufgebaut" else "Verbindung verloren, neuer Versuch")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures++
                    // Ein ausgeschaltetes Gerät scheitert alle halbe Minute aus demselben Grund. Einmal genügt, sonst
                    // verdrängen die Wiederholungen die Einträge der Fahrten aus dem Protokoll.
                    val reason = e.message ?: e.javaClass.simpleName
                    if (reason != loggedReason) log("Verbindung fehlgeschlagen: $reason (weitere Versuche laufen)")
                    loggedReason = reason
                } finally {
                    transport = null
                    onDisconnected()
                    t.close()
                }
                linkState.value = if (everConnected) LinkState.RECONNECTING else LinkState.CONNECTING
                delay(min(retryDelayMs * (failures + 1), MAX_RETRY_DELAY_MS))
            }
        }
        job = newJob
        newJob.invokeOnCompletion { if (job === newJob) linkState.value = LinkState.DISCONNECTED }
        newJob.start()
    }

    /** Wartet, bis die Verbindung abbricht. Liefert `true`, wenn sie nur verstummt ist (Funkstille). */
    private suspend fun awaitLoss(t: GattTransport): Boolean = coroutineScope {
        val dropped = launch { t.connected.first { !it } }
        if (silenceTimeoutMs <= 0) {
            dropped.join()
            return@coroutineScope false
        }
        var silent = false
        var seen = received
        while (dropped.isActive) {
            // endet vorzeitig, sobald der Transport die Trennung meldet
            withTimeoutOrNull(silenceTimeoutMs) { dropped.join() }
            if (!dropped.isActive) break
            if (received == seen) {
                silent = true
                break
            }
            seen = received
        }
        dropped.cancel()
        silent
    }

    fun disconnect() {
        val old = job
        job = null
        old?.cancel()
        linkState.value = LinkState.DISCONNECTED
    }

    private companion object {
        const val MAX_RETRY_DELAY_MS = 10_000L
    }
}

/** DIRCON (Wahoo Direct Connect) als [GattTransport]: dieselben Characteristics über TCP. */
class DirconTransport(
    scope: CoroutineScope,
    private val host: String,
    private val port: Int = DirconCodec.DEFAULT_PORT,
    io: CoroutineDispatcher = Dispatchers.IO,
) : GattTransport {
    private val client = DirconClient(scope, io)
    private var services: List<UUID> = emptyList()

    override val connected: StateFlow<Boolean> get() = client.connected
    override val notifications: SharedFlow<Pair<UUID, ByteArray>> get() = client.notifications

    override suspend fun open() {
        client.connect(host, port)
        services = client.discoverServices()
    }

    override suspend fun characteristics(service: UUID): List<UUID> =
        if (service in services) client.discoverCharacteristics(service).map { it.uuid } else emptyList()

    override suspend fun read(service: UUID, characteristic: UUID): ByteArray = client.read(characteristic)

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray) = client.write(characteristic, value)

    override suspend fun subscribe(service: UUID, characteristic: UUID) = client.enableNotifications(characteristic)

    override fun close() = client.close()
}
