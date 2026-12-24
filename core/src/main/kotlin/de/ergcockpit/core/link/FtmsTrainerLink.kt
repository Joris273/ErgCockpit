package de.ergcockpit.core.link

import de.ergcockpit.core.engine.DeviceInfo
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.TrainerData
import de.ergcockpit.core.engine.TrainerLink
import de.ergcockpit.core.engine.Transport
import de.ergcockpit.core.protocol.BleUuids
import de.ergcockpit.core.protocol.ControlPointResponse
import de.ergcockpit.core.protocol.CyclingPowerCodec
import de.ergcockpit.core.protocol.CyclingPowerMeasurement
import de.ergcockpit.core.protocol.FtmsCodec
import de.ergcockpit.core.protocol.FtmsFeatures
import de.ergcockpit.core.protocol.FtmsStatus
import de.ergcockpit.core.protocol.PowerRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * Smarttrainer über den Fitness Machine Service (0x1826). Hat das Gerät keinen FTMS, liefert der
 * Link wenigstens die Leistung aus dem Cycling Power Service (0x1818); eine ERG-Steuerung gibt es
 * dann nicht.
 *
 * Ablauf nach dem Verbinden: Indoor Bike Data und Control Point abonnieren, Kontrolle anfordern
 * (0x00), starten (0x07). Die Sollleistung geht mit 0x05 hinaus und gilt erst als gesetzt, wenn
 * der Trainer sie über die Indication 0x80 bestätigt hat. Nach einem Verbindungsabbruch wird der
 * letzte Sollwert erneut gesendet.
 */
class FtmsTrainerLink(
    scope: CoroutineScope,
    private val name: String,
    private val transportKind: Transport,
    transportFactory: () -> GattTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    retryDelayMs: Long = 2000,
    private val responseTimeoutMs: Long = 2500,
    log: (String) -> Unit = {},
    silenceTimeoutMs: Long = 0,
    trace: ((characteristic: UUID, value: ByteArray) -> Unit)? = null,
) : GattLink(scope, transportFactory, retryDelayMs, log, silenceTimeoutMs, trace), TrainerLink {

    private enum class Mode { NONE, FTMS, POWER_ONLY }

    private sealed interface Demand {
        data class Erg(val watts: Int) : Demand
        data class Sim(val gradePct: Double, val crr: Double, val cwKgM: Double) : Demand
    }

    override val state: StateFlow<LinkState> get() = linkState
    private val deviceInfo = MutableStateFlow<DeviceInfo?>(null)
    override val info: StateFlow<DeviceInfo?> get() = deviceInfo
    private val trainerData = MutableSharedFlow<TrainerData>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val data: SharedFlow<TrainerData> get() = trainerData

    /** Fähigkeiten und Leistungsbereich laut Gerät, sobald gelesen */
    var features: FtmsFeatures? = null
        private set
    var powerRange: PowerRange? = null
        private set

    @Volatile
    private var mode = Mode.NONE

    @Volatile
    private var hasControl = false

    @Volatile
    private var demand: Demand? = null
    @Volatile
    private var pendingResponse: CompletableDeferred<ControlPointResponse>? = null
    private val commandLock = Mutex()
    private var previousPower: CyclingPowerMeasurement? = null

    override suspend fun setup(t: GattTransport) {
        val ftms = t.characteristics(BleUuids.FTMS_SERVICE)
        var battery: Int? = null
        if (BleUuids.FTMS_INDOOR_BIKE_DATA in ftms && BleUuids.FTMS_CONTROL_POINT in ftms) {
            if (BleUuids.FTMS_FEATURE in ftms) {
                features = optional { FtmsCodec.parseFeatures(t.read(BleUuids.FTMS_SERVICE, BleUuids.FTMS_FEATURE)) }
            }
            if (BleUuids.FTMS_SUPPORTED_POWER_RANGE in ftms) {
                powerRange = optional { FtmsCodec.parsePowerRange(t.read(BleUuids.FTMS_SERVICE, BleUuids.FTMS_SUPPORTED_POWER_RANGE)) }
            }
            t.subscribe(BleUuids.FTMS_SERVICE, BleUuids.FTMS_INDOOR_BIKE_DATA)
            t.subscribe(BleUuids.FTMS_SERVICE, BleUuids.FTMS_CONTROL_POINT)
            if (BleUuids.FTMS_STATUS in ftms) t.subscribe(BleUuids.FTMS_SERVICE, BleUuids.FTMS_STATUS)
            mode = Mode.FTMS
            acquireControl(t)
        } else {
            val power = t.characteristics(BleUuids.CPS_SERVICE)
            if (BleUuids.CPS_MEASUREMENT !in power) throw IOException("weder Fitness Machine noch Cycling Power Service gefunden")
            t.subscribe(BleUuids.CPS_SERVICE, BleUuids.CPS_MEASUREMENT)
            previousPower = null
            mode = Mode.POWER_ONLY
            log("kein FTMS: nur Leistungsmessung, keine ERG-Steuerung")
        }
        if (BleUuids.BATTERY_LEVEL in t.characteristics(BleUuids.BATTERY_SERVICE)) {
            battery = optional { t.read(BleUuids.BATTERY_SERVICE, BleUuids.BATTERY_LEVEL).firstOrNull()?.toInt()?.and(0xFF) }
        }
        val erg = mode == Mode.FTMS && (features?.supportsPowerTarget ?: true)
        val freeRide = mode == Mode.FTMS && (features?.supportsSimulation ?: true)
        deviceInfo.value = DeviceInfo(name, transportKind, supportsErg = erg, batteryPct = battery, supportsFreeRide = freeRide)
    }

    override suspend fun onConnected(t: GattTransport) {
        when (val d = demand) {
            is Demand.Erg -> setTargetPower(d.watts)
            is Demand.Sim -> setSimulation(d.gradePct, d.crr, d.cwKgM)
            null -> Unit
        }
    }

    override fun onDisconnected() {
        mode = Mode.NONE
        hasControl = false
        // Kein cancel(): das wäre beim wartenden Aufrufer ein Abbruch und beendete dessen Kommandoschleife.
        pendingResponse?.completeExceptionally(IOException("Verbindung verloren"))
    }

    override fun abortPendingCommand() {
        pendingResponse?.completeExceptionally(IOException("für die Notfreigabe abgebrochen"))
    }

    /**
     * Befund K1: Freigabe als Kaskade. Erst freie Fahrt (0x11), sofern das Gerät sie laut Feature-Bits kann; lehnt
     * es ab oder antwortet nicht, die niedrigste Sollleistung (0x05 mit 0 W, auf den Gerätebereich begrenzt);
     * scheitert auch das, Reset (0x01), der den Trainer in seinen Grundzustand ohne ERG-Sollwert zurückholt.
     */
    override suspend fun release(crr: Double, cwKgM: Double): Boolean {
        if (features?.supportsSimulation != false) {
            if (setSimulation(0.0, crr, cwKgM)) return true
            log("Freie Fahrt nicht bestätigt – Ersatz: niedrigste Sollleistung")
        }
        if (setTargetPower(0)) return true
        log("Niedrigste Sollleistung nicht bestätigt – Ersatz: Reset des Trainers")
        val t = transport ?: return false
        if (mode != Mode.FTMS) return false
        return try {
            val ok = command(t, FtmsCodec.reset())?.success == true
            // Nach einem Reset muss die Kontrolle neu angefordert werden
            hasControl = false
            ok
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Reset nicht gesendet: ${e.message}")
            false
        }
    }

    override fun onNotification(characteristic: UUID, value: ByteArray) {
        when (characteristic) {
            BleUuids.FTMS_INDOOR_BIKE_DATA -> FtmsCodec.parseIndoorBikeData(value)?.let {
                trainerData.tryEmit(TrainerData(clock(), it.powerW, it.cadenceRpm, it.speedKmh))
            }
            BleUuids.FTMS_CONTROL_POINT -> FtmsCodec.parseControlPointResponse(value)?.let { pendingResponse?.complete(it) }
            BleUuids.FTMS_STATUS -> when (FtmsCodec.parseStatus(value)) {
                FtmsStatus.ControlPermissionLost, FtmsStatus.Reset -> hasControl = false
                else -> Unit
            }
            BleUuids.CPS_MEASUREMENT -> if (mode == Mode.POWER_ONLY) {
                CyclingPowerCodec.parseMeasurement(value)?.let { m ->
                    val cadence = previousPower?.let { CyclingPowerCodec.cadenceRpm(it, m) }
                    if (m.crankRevolutions != null) previousPower = m
                    trainerData.tryEmit(TrainerData(clock(), m.powerW, cadence, null))
                }
            }
        }
    }

    override suspend fun setTargetPower(watts: Int): Boolean {
        demand = Demand.Erg(watts)
        val range = powerRange
        val clamped = if (range != null && range.maxW > range.minW) watts.coerceIn(range.minW, range.maxW) else watts.coerceAtLeast(0)
        return controlled(FtmsCodec.setTargetPower(clamped))
    }

    override suspend fun setSimulation(gradePct: Double, crr: Double, cwKgM: Double): Boolean {
        demand = Demand.Sim(gradePct, crr, cwKgM)
        return controlled(FtmsCodec.setSimulation(0.0, gradePct, crr, cwKgM))
    }

    /** Sendet ein Kommando, das die Kontrolle voraussetzt, und holt sie bei Bedarf zurück. */
    private suspend fun controlled(command: ByteArray): Boolean {
        val t = transport ?: return false
        if (mode != Mode.FTMS) return false
        return try {
            if (!hasControl && !acquireControl(t)) return false
            var response = command(t, command)
            if (response?.resultCode == RESULT_CONTROL_NOT_PERMITTED) {
                hasControl = false
                if (!acquireControl(t)) return false
                response = command(t, command)
            }
            if (response != null && !response.success) log("Trainer lehnt Kommando ab: ${response.resultText}")
            response?.success == true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Kommando nicht gesendet: ${e.message}")
            false
        }
    }

    private suspend fun acquireControl(t: GattTransport): Boolean {
        val granted = command(t, FtmsCodec.requestControl())?.success == true
        hasControl = granted
        if (granted) {
            command(t, FtmsCodec.startOrResume())
            log("Trainer hat die Steuerung freigegeben (ERG bereit)")
        } else {
            log("Trainer gibt die Kontrolle nicht frei")
        }
        return granted
    }

    private suspend fun command(t: GattTransport, bytes: ByteArray): ControlPointResponse? = commandLock.withLock {
        val deferred = CompletableDeferred<ControlPointResponse>()
        pendingResponse = deferred
        try {
            t.write(BleUuids.FTMS_SERVICE, BleUuids.FTMS_CONTROL_POINT, bytes)
            val opcode = bytes[0].toInt() and 0xFF
            withTimeoutOrNull(responseTimeoutMs) { deferred.await() }?.takeIf { it.requestOpcode == opcode }
        } finally {
            pendingResponse = null
        }
    }

    private inline fun <T> optional(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val RESULT_CONTROL_NOT_PERMITTED = 0x05
    }
}
