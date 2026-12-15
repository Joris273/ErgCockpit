package de.ergcockpit.core.engine

import de.ergcockpit.core.protocol.EcgFrame
import de.ergcockpit.core.protocol.HeartRateMeasurement
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class LinkState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING }

enum class Transport { BLE, DIRCON, SIMULATOR }

/** Messwerte des Trainers zu einem Zeitpunkt. */
data class TrainerData(
    val timeMs: Long,
    val powerW: Int?,
    val cadenceRpm: Double?,
    val speedKmh: Double?,
)

data class DeviceInfo(
    val name: String,
    val transport: Transport,
    val supportsErg: Boolean = true,
    val batteryPct: Int? = null,
    val rssi: Int? = null,
)

/** Ein HR-Paket mit seiner Ankunftszeit. */
data class HeartPacket(val timeMs: Long, val measurement: HeartRateMeasurement)

/** Ein EKG-Frame mit seiner Ankunftszeit. */
class EcgPacket(val timeMs: Long, val frame: EcgFrame)

/**
 * Abstraktion des Smarttrainers, unabhängig vom Transport (BLE, DIRCON, Simulator).
 * Implementierungen verbinden sich nach einem Abbruch selbstständig neu; die Aufzeichnung
 * läuft währenddessen weiter.
 */
interface TrainerLink {
    val state: StateFlow<LinkState>
    val info: StateFlow<DeviceInfo?>
    val data: SharedFlow<TrainerData>

    fun connect()
    fun disconnect()

    /** Setzt die ERG-Sollleistung; `false`, wenn der Trainer das Kommando nicht angenommen hat. */
    suspend fun setTargetPower(watts: Int): Boolean

    /** Schaltet in den Simulationsmodus (freie Fahrt) mit den gegebenen Widerstandswerten. */
    suspend fun setSimulation(gradePct: Double, crr: Double, cwKgM: Double): Boolean
}

/** Abstraktion des Pulsgurts: Herzfrequenz mit R-R-Intervallen, optional Roh-EKG. */
interface HeartLink {
    val state: StateFlow<LinkState>
    val info: StateFlow<DeviceInfo?>
    val packets: SharedFlow<HeartPacket>
    val ecg: SharedFlow<EcgPacket>

    /** `true`, solange der EKG-Stream läuft */
    val ecgActive: StateFlow<Boolean>

    fun connect()
    fun disconnect()
    fun setEcgEnabled(enabled: Boolean)
}
