package de.ergcockpit.device

import android.content.Context
import de.ergcockpit.core.engine.AccPacket
import de.ergcockpit.core.engine.DeviceInfo
import de.ergcockpit.core.engine.EcgPacket
import de.ergcockpit.core.engine.HeartLink
import de.ergcockpit.core.engine.HeartPacket
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.TrainerData
import de.ergcockpit.core.engine.TrainerLink
import de.ergcockpit.core.engine.Transport
import de.ergcockpit.core.link.DirconTransport
import de.ergcockpit.core.link.FtmsTrainerLink
import de.ergcockpit.core.link.GattHeartLink
import de.ergcockpit.core.link.GattTransport
import de.ergcockpit.core.sim.SimArtifact
import de.ergcockpit.core.sim.SimulatedDevices
import de.ergcockpit.core.diag.RawPacketLog
import de.ergcockpit.data.AppLog
import de.ergcockpit.ride.DiagnosticsRecorder
import de.ergcockpit.ride.RideClock
import de.ergcockpit.data.AppSettings
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.TrainerTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Hält die Verbindungen zu Trainer und Pulsgurt passend zu den Einstellungen. Ändert sich die
 * Geräteauswahl, werden die Links neu aufgebaut; alle Abnehmer (Engine, Sensor-Manager) hängen an
 * den hier zusammengeführten Flows und merken vom Wechsel nichts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: SettingsStore,
    private val log: AppLog,
    private val diagnostics: DiagnosticsRecorder,
) {
    private data class Selection(
        val simulator: Boolean,
        val trainerTransport: String,
        val trainerAddress: String,
        val trainerName: String,
        val dirconHost: String,
        val dirconPort: Int,
        val dirconName: String,
        val heartAddress: String,
        val heartName: String,
        val ftpW: Int,
    )

    private val trainerLink = MutableStateFlow<TrainerLink?>(null)
    private val heartLink = MutableStateFlow<HeartLink?>(null)
    private var simulated: SimulatedDevices? = null

    // Diagnosemodus: jedes empfangene Paket unverändert mitschreiben (ohne laufendes Protokoll ohne Wirkung).
    // Steht vor dem init-Block, der die Verbindungen aufbaut.
    private val trainerTrace: (UUID, ByteArray) -> Unit = { uuid, value -> diagnostics.raw(RideClock.now(), RawPacketLog.SOURCE_TRAINER, uuid, value) }
    private val heartTrace: (UUID, ByteArray) -> Unit = { uuid, value -> diagnostics.raw(RideClock.now(), RawPacketLog.SOURCE_HEART, uuid, value) }

    val trainer: StateFlow<TrainerLink?> get() = trainerLink
    val heart: StateFlow<HeartLink?> get() = heartLink

    val trainerState: StateFlow<LinkState> = trainerLink.flatMapLatest { it?.state ?: flowOf(LinkState.DISCONNECTED) }
        .stateIn(scope, SharingStarted.Eagerly, LinkState.DISCONNECTED)
    val heartState: StateFlow<LinkState> = heartLink.flatMapLatest { it?.state ?: flowOf(LinkState.DISCONNECTED) }
        .stateIn(scope, SharingStarted.Eagerly, LinkState.DISCONNECTED)
    val trainerInfo: StateFlow<DeviceInfo?> = trainerLink.flatMapLatest { it?.info ?: flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val heartInfo: StateFlow<DeviceInfo?> = heartLink.flatMapLatest { it?.info ?: flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val ecgActive: StateFlow<Boolean> = heartLink.flatMapLatest { it?.ecgActive ?: flowOf(false) }
        .stateIn(scope, SharingStarted.Eagerly, false)

    val trainerData: Flow<TrainerData> = trainerLink.flatMapLatest { it?.data ?: emptyFlow() }
    val heartPackets: Flow<HeartPacket> = heartLink.flatMapLatest { it?.packets ?: emptyFlow() }
    val ecgPackets: Flow<EcgPacket> = heartLink.flatMapLatest { it?.ecg ?: emptyFlow() }
    val accPackets: Flow<AccPacket> = heartLink.flatMapLatest { it?.acc ?: emptyFlow() }
    val accActive: StateFlow<Boolean> = heartLink.flatMapLatest { it?.accActive ?: flowOf(false) }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** letzte Messwerte für die Anzeige im Sensor-Manager */
    val lastTrainerData: StateFlow<TrainerData?> = trainerData.map<TrainerData, TrainerData?> { it }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val lastHeartPacket: StateFlow<HeartPacket?> = heartPackets.map<HeartPacket, HeartPacket?> { it }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val isSimulated: Boolean get() = simulated != null

    init {
        scope.launch {
            settings.settings.map { it.selection() }.distinctUntilChanged().collect { rebuild(it) }
        }
        scope.launch {
            settings.settings.map { it.ecgEnabled }.distinctUntilChanged().collect { heartLink.value?.setEcgEnabled(it) }
        }
    }

    private fun AppSettings.selection() = Selection(
        simulator, trainerTransport, trainerAddress, trainerName, dirconHost, dirconPort, dirconName, heartAddress, heartName,
        // Der Simulator braucht die FTP für seine Herzfrequenz-Kurve; echte Geräte nicht.
        if (simulator) ftpW else 0,
    )

    @Synchronized
    private fun rebuild(selection: Selection) {
        trainerLink.value?.disconnect()
        heartLink.value?.disconnect()
        simulated = null
        if (selection.simulator) {
            val sim = SimulatedDevices(scope, ftpW = selection.ftpW, clock = RideClock::now)
            simulated = sim
            trainerLink.value = sim.trainer
            heartLink.value = sim.heart
            log.info(TAG, "Simulator aktiv")
        } else {
            trainerLink.value = when {
                selection.trainerTransport == TrainerTransport.DIRCON && selection.dirconHost.isNotBlank() -> FtmsTrainerLink(
                    scope = scope,
                    name = selection.dirconName.ifBlank { selection.dirconHost },
                    transportKind = Transport.DIRCON,
                    transportFactory = { DirconTransport(scope, selection.dirconHost, selection.dirconPort) },
                    log = { log.info("$TAG/Trainer", it) },
                    silenceTimeoutMs = SILENCE_TIMEOUT_MS,
                    clock = RideClock::now,
                    trace = trainerTrace,
                )
                selection.trainerTransport == TrainerTransport.BLE && selection.trainerAddress.isNotBlank() -> FtmsTrainerLink(
                    scope = scope,
                    name = selection.trainerName.ifBlank { selection.trainerAddress },
                    transportKind = Transport.BLE,
                    transportFactory = bleFactory(selection.trainerAddress),
                    log = { log.info("$TAG/Trainer", it) },
                    silenceTimeoutMs = SILENCE_TIMEOUT_MS,
                    clock = RideClock::now,
                    trace = trainerTrace,
                )
                else -> null
            }
            heartLink.value = if (selection.heartAddress.isBlank()) {
                null
            } else {
                GattHeartLink(
                    scope = scope,
                    name = selection.heartName.ifBlank { selection.heartAddress },
                    transportFactory = bleFactory(selection.heartAddress),
                    log = { log.info("$TAG/Gurt", it) },
                    silenceTimeoutMs = SILENCE_TIMEOUT_MS,
                    clock = RideClock::now,
                    trace = heartTrace,
                )
            }
        }
        heartLink.value?.setEcgEnabled(settings.settings.value.ecgEnabled)
        connectAll()
    }

    /** Stand der Verbindungen als Text für das Diagnosepaket. */
    fun describe(): String = buildString {
        append("Simulator: ").append(if (isSimulated) "ja" else "nein").append('\n')
        append("Trainer: ").append(trainerState.value).append(" · ").append(trainerInfo.value ?: "nicht gewählt").append('\n')
        append("Gurt: ").append(heartState.value).append(" · ").append(heartInfo.value ?: "nicht gewählt").append('\n')
        append("EKG-Strom: ").append(if (ecgActive.value) "läuft" else "aus").append(" · Beschleunigung: ").append(if (accActive.value) "läuft" else "aus").append('\n')
    }

    /** Liefert je Verbindungsversuch einen neuen Transport (jeder wird genau einmal geöffnet und geschlossen). */
    private fun bleFactory(address: String): () -> GattTransport = { BleGattTransport(context, address) }

    /** Verbindet alle ausgewählten Geräte (ohne Bluetooth-Berechtigung nur Simulator und DIRCON). */
    @Synchronized
    fun connectAll() {
        val bluetooth = hasBluetoothPermission(context)
        trainerLink.value?.let { link ->
            if (isSimulated || bluetooth || settings.settings.value.trainerTransport == TrainerTransport.DIRCON) link.connect()
        }
        heartLink.value?.let { if (isSimulated || bluetooth) it.connect() }
    }

    @Synchronized
    fun disconnectAll() {
        trainerLink.value?.disconnect()
        heartLink.value?.disconnect()
    }

    /** Simulator: Störung in den Pulsgurt einspeisen. Ohne Simulator ohne Wirkung. */
    fun inject(artifact: SimArtifact) {
        simulated?.inject(artifact)
    }

    /** Simulator: Treten an/aus. */
    var simulatedPedaling: Boolean
        get() = simulated?.pedaling ?: true
        set(value) {
            simulated?.pedaling = value
        }

    private companion object {
        const val TAG = "Geräte"

        /** kommen so lange keine Daten, gilt die Verbindung als verloren (Trainer und Gurt senden mind. 1 Hz) */
        const val SILENCE_TIMEOUT_MS = 6_000L
    }
}
