package de.ergcockpit.core.engine

import de.ergcockpit.core.protocol.AccFrame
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

/** @param supportsFreeRide der Trainer kann gegen eine Steigung frei gefahren werden (nötig für die All-outs des RPO-Tests) */
data class DeviceInfo(
    val name: String,
    val transport: Transport,
    val supportsErg: Boolean = true,
    val batteryPct: Int? = null,
    val rssi: Int? = null,
    val supportsFreeRide: Boolean = true,
)

/** Ein HR-Paket mit seiner Ankunftszeit. */
data class HeartPacket(val timeMs: Long, val measurement: HeartRateMeasurement)

/** Ein EKG-Frame mit seiner Ankunftszeit. */
class EcgPacket(val timeMs: Long, val frame: EcgFrame)

/**
 * Beschleunigungswerte des Brustgurts mit ihrer Ankunftszeit (= Zeit des letzten Samples).
 *
 * @param rateHz Abtastrate; die Samples liegen gleichmäßig verteilt vor [timeMs]
 */
class AccPacket(val timeMs: Long, val frame: AccFrame, val rateHz: Int)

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

    /**
     * Entlässt den Trainer aus dem ERG-Modus (Pause, Ende, Fehler). `false`, wenn kein Weg bestätigt wurde.
     */
    suspend fun release(crr: Double, cwKgM: Double): Boolean = setSimulation(0.0, crr, cwKgM)

    /** Bricht ein Kommando ab, das noch auf die Antwort des Trainers wartet, damit eine Notfreigabe sofort senden kann. */
    fun abortPendingCommand() {}
}

/**
 * Abstraktion des Pulsgurts: Herzfrequenz mit R-R-Intervallen, optional Roh-EKG und Beschleunigung
 * (Brustkorbbewegung für die Atemfrequenz). Beschleunigung läuft von selbst, sobald der Gurt sie anbietet.
 */
interface HeartLink {
    val state: StateFlow<LinkState>
    val info: StateFlow<DeviceInfo?>
    val packets: SharedFlow<HeartPacket>
    val ecg: SharedFlow<EcgPacket>
    val acc: SharedFlow<AccPacket>

    /** `true`, solange der EKG-Stream läuft */
    val ecgActive: StateFlow<Boolean>

    /** `true`, solange der Beschleunigungsstrom läuft */
    val accActive: StateFlow<Boolean>

    fun connect()
    fun disconnect()
    fun setEcgEnabled(enabled: Boolean)
}
