package de.ergcockpit.core.link

import de.ergcockpit.core.engine.DeviceInfo
import de.ergcockpit.core.engine.EcgPacket
import de.ergcockpit.core.engine.HeartLink
import de.ergcockpit.core.engine.HeartPacket
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.Transport
import de.ergcockpit.core.protocol.BleUuids
import de.ergcockpit.core.protocol.HeartRateCodec
import de.ergcockpit.core.protocol.PmdControlResponse
import de.ergcockpit.core.protocol.PolarPmdCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * Pulsgurt über den Heart Rate Service (0x180D) mit allen R-R-Intervallen je Paket. Bietet das
 * Gerät den Polar-Messdatendienst (PMD), kann zusätzlich das Roh-EKG mit 130 Hz laufen.
 */
class GattHeartLink(
    scope: CoroutineScope,
    private val name: String,
    transportFactory: () -> GattTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    retryDelayMs: Long = 2000,
    private val responseTimeoutMs: Long = 3000,
    log: (String) -> Unit = {},
    silenceTimeoutMs: Long = 0,
) : GattLink(scope, transportFactory, retryDelayMs, log, silenceTimeoutMs), HeartLink {

    override val state: StateFlow<LinkState> get() = linkState
    private val deviceInfo = MutableStateFlow<DeviceInfo?>(null)
    override val info: StateFlow<DeviceInfo?> get() = deviceInfo
    private val heartPackets = MutableSharedFlow<HeartPacket>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val packets: SharedFlow<HeartPacket> get() = heartPackets
    private val ecgPackets = MutableSharedFlow<EcgPacket>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val ecg: SharedFlow<EcgPacket> get() = ecgPackets
    private val ecgRunning = MutableStateFlow(false)
    override val ecgActive: StateFlow<Boolean> get() = ecgRunning

    /** `true`, wenn das verbundene Gerät Roh-EKG liefern kann */
    private val pmdAvailable = MutableStateFlow(false)
    val ecgSupported: StateFlow<Boolean> get() = pmdAvailable

    @Volatile
    private var ecgWanted = false
    private var pmdSubscribed = false
    @Volatile
    private var pendingResponse: CompletableDeferred<PmdControlResponse>? = null
    private val pmdLock = Mutex()

    override suspend fun setup(t: GattTransport) {
        if (BleUuids.HRS_MEASUREMENT !in t.characteristics(BleUuids.HRS_SERVICE)) {
            throw IOException("kein Heart Rate Service gefunden")
        }
        t.subscribe(BleUuids.HRS_SERVICE, BleUuids.HRS_MEASUREMENT)
        var battery: Int? = null
        if (BleUuids.BATTERY_LEVEL in t.characteristics(BleUuids.BATTERY_SERVICE)) {
            battery = try {
                t.read(BleUuids.BATTERY_SERVICE, BleUuids.BATTERY_LEVEL).firstOrNull()?.toInt()?.and(0xFF)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        val pmd = t.characteristics(BleUuids.PMD_SERVICE)
        pmdAvailable.value = BleUuids.PMD_CONTROL_POINT in pmd && BleUuids.PMD_DATA in pmd
        pmdSubscribed = false
        deviceInfo.value = DeviceInfo(name, Transport.BLE, supportsErg = false, batteryPct = battery)
    }

    override suspend fun onConnected(t: GattTransport) {
        if (ecgWanted) switchEcg(t, true)
    }

    override fun onDisconnected() {
        ecgRunning.value = false
        pmdAvailable.value = false
        pendingResponse?.cancel()
    }

    override fun onNotification(characteristic: UUID, value: ByteArray) {
        when (characteristic) {
            BleUuids.HRS_MEASUREMENT -> HeartRateCodec.parse(value)?.let { heartPackets.tryEmit(HeartPacket(clock(), it)) }
            BleUuids.PMD_DATA -> PolarPmdCodec.parseEcgFrame(value)?.let { ecgPackets.tryEmit(EcgPacket(clock(), it)) }
            BleUuids.PMD_CONTROL_POINT -> PolarPmdCodec.parseControlResponse(value)?.let { pendingResponse?.complete(it) }
        }
    }

    override fun setEcgEnabled(enabled: Boolean) {
        ecgWanted = enabled
        val t = transport ?: return
        scope.launch { switchEcg(t, enabled) }
    }

    private suspend fun switchEcg(t: GattTransport, on: Boolean) {
        if (!pmdAvailable.value || ecgRunning.value == on) return
        try {
            pmdLock.withLock {
                if (ecgRunning.value == on) return
                if (!pmdSubscribed) {
                    t.subscribe(BleUuids.PMD_SERVICE, BleUuids.PMD_CONTROL_POINT)
                    t.subscribe(BleUuids.PMD_SERVICE, BleUuids.PMD_DATA)
                    pmdSubscribed = true
                }
                val deferred = CompletableDeferred<PmdControlResponse>()
                pendingResponse = deferred
                val response = try {
                    t.write(BleUuids.PMD_SERVICE, BleUuids.PMD_CONTROL_POINT, if (on) PolarPmdCodec.startEcg() else PolarPmdCodec.stopEcg())
                    withTimeoutOrNull(responseTimeoutMs) { deferred.await() }
                } finally {
                    pendingResponse = null
                }
                when {
                    response == null -> log("EKG: keine Antwort des Gurts")
                    response.success || response.errorCode == PMD_ALREADY_IN_STATE -> ecgRunning.value = on
                    else -> log("EKG: ${response.errorText}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("EKG nicht umgeschaltet: ${e.message}")
        }
    }

    private companion object {
        const val PMD_ALREADY_IN_STATE = 6
    }
}
