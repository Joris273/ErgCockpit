package de.ergcockpit.core.protocol

import kotlin.math.roundToInt

/** Inhalt einer Indoor-Bike-Data-Notification (0x2AD2); nicht gesendete Felder sind `null`. */
data class IndoorBikeData(
    val speedKmh: Double? = null,
    val avgSpeedKmh: Double? = null,
    val cadenceRpm: Double? = null,
    val avgCadenceRpm: Double? = null,
    val totalDistanceM: Int? = null,
    val resistanceLevel: Int? = null,
    val powerW: Int? = null,
    val avgPowerW: Int? = null,
    val totalEnergyKcal: Int? = null,
    val heartRateBpm: Int? = null,
    val metabolicEquivalent: Double? = null,
    val elapsedTimeS: Int? = null,
    val remainingTimeS: Int? = null,
)

/** Antwort des Trainers auf ein Control-Point-Kommando (Indication mit Opcode 0x80). */
data class ControlPointResponse(val requestOpcode: Int, val resultCode: Int) {
    val success: Boolean get() = resultCode == FtmsCodec.RESULT_SUCCESS

    val resultText: String
        get() = when (resultCode) {
            FtmsCodec.RESULT_SUCCESS -> "Erfolg"
            0x02 -> "Kommando nicht unterstützt"
            0x03 -> "ungültiger Parameter"
            0x04 -> "Ausführung fehlgeschlagen"
            0x05 -> "Steuerung nicht erlaubt"
            else -> "unbekannter Code $resultCode"
        }
}

/** Fähigkeiten laut Fitness Machine Feature (0x2ACC). */
data class FtmsFeatures(val machineFeatures: Long, val targetSettings: Long) {
    val supportsPowerTarget: Boolean get() = targetSettings and (1L shl 3) != 0L
    val supportsResistanceTarget: Boolean get() = targetSettings and (1L shl 2) != 0L
    val supportsSimulation: Boolean get() = targetSettings and (1L shl 13) != 0L
    val reportsCadence: Boolean get() = machineFeatures and (1L shl 1) != 0L
    val reportsPower: Boolean get() = machineFeatures and (1L shl 14) != 0L
}

data class PowerRange(val minW: Int, val maxW: Int, val incrementW: Int)

/** Meldungen der Fitness Machine Status Characteristic (0x2ADA), soweit hier ausgewertet. */
sealed interface FtmsStatus {
    data object Reset : FtmsStatus
    data object StoppedOrPaused : FtmsStatus
    data object StartedOrResumed : FtmsStatus
    data class TargetPowerChanged(val watts: Int) : FtmsStatus
    data object ControlPermissionLost : FtmsStatus
    data class Other(val opcode: Int) : FtmsStatus
}

/**
 * Byte-genaue Kodierung und Dekodierung des Fitness Machine Service (FTMS 1.0).
 * Alle Mehrbyte-Felder sind Little Endian.
 */
object FtmsCodec {

    const val OP_REQUEST_CONTROL = 0x00
    const val OP_RESET = 0x01
    const val OP_SET_TARGET_RESISTANCE = 0x04
    const val OP_SET_TARGET_POWER = 0x05
    const val OP_START_RESUME = 0x07
    const val OP_STOP_PAUSE = 0x08
    const val OP_SET_SIMULATION = 0x11
    const val OP_RESPONSE = 0x80
    const val RESULT_SUCCESS = 0x01

    /**
     * Zerlegt Indoor Bike Data. Bit 0 der Flags („More Data“) ist invertiert: steht es auf 0,
     * ist die Momentangeschwindigkeit enthalten.
     *
     * @return `null`, wenn das Paket kürzer ist, als seine Flags ankündigen
     */
    fun parseIndoorBikeData(bytes: ByteArray): IndoorBikeData? {
        if (bytes.size < 2) return null
        val r = ByteReader(bytes)
        val flags = r.u16()
        var d = IndoorBikeData()
        fun bit(n: Int) = flags and (1 shl n) != 0
        try {
            if (!bit(0)) d = d.copy(speedKmh = need(r, 2).u16() / 100.0)
            if (bit(1)) d = d.copy(avgSpeedKmh = need(r, 2).u16() / 100.0)
            if (bit(2)) d = d.copy(cadenceRpm = need(r, 2).u16() / 2.0)
            if (bit(3)) d = d.copy(avgCadenceRpm = need(r, 2).u16() / 2.0)
            if (bit(4)) d = d.copy(totalDistanceM = need(r, 3).u24())
            if (bit(5)) d = d.copy(resistanceLevel = need(r, 2).s16())
            if (bit(6)) d = d.copy(powerW = need(r, 2).s16())
            if (bit(7)) d = d.copy(avgPowerW = need(r, 2).s16())
            if (bit(8)) {
                need(r, 5)
                d = d.copy(totalEnergyKcal = r.u16().takeIf { it != 0xFFFF })
                r.skip(3) // Energie je Stunde (uint16) und je Minute (uint8)
            }
            if (bit(9)) d = d.copy(heartRateBpm = need(r, 1).u8())
            if (bit(10)) d = d.copy(metabolicEquivalent = need(r, 1).u8() / 10.0)
            if (bit(11)) d = d.copy(elapsedTimeS = need(r, 2).u16())
            if (bit(12)) d = d.copy(remainingTimeS = need(r, 2).u16())
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
        return d
    }

    private fun need(r: ByteReader, bytes: Int): ByteReader {
        if (!r.has(bytes)) throw IndexOutOfBoundsException()
        return r
    }

    fun requestControl(): ByteArray = byteArrayOf(OP_REQUEST_CONTROL.toByte())

    fun reset(): ByteArray = byteArrayOf(OP_RESET.toByte())

    fun startOrResume(): ByteArray = byteArrayOf(OP_START_RESUME.toByte())

    /** @param pause `true` = Pause (0x02), `false` = Stopp (0x01) */
    fun stopOrPause(pause: Boolean): ByteArray = byteArrayOf(OP_STOP_PAUSE.toByte(), if (pause) 0x02 else 0x01)

    /** ERG-Modus: Sollleistung in Watt (sint16, Auflösung 1 W). */
    fun setTargetPower(watts: Int): ByteArray {
        val w = watts.coerceIn(0, 4000)
        return byteArrayOf(OP_SET_TARGET_POWER.toByte(), (w and 0xFF).toByte(), ((w shr 8) and 0xFF).toByte())
    }

    /**
     * Simulationsparameter für Freifahrt/Steigung.
     *
     * @param windMs Windgeschwindigkeit in m/s (Auflösung 0,001)
     * @param gradePct Steigung in Prozent (Auflösung 0,01)
     * @param crr Rollwiderstandsbeiwert (Auflösung 0,0001)
     * @param cwKgM Luftwiderstand 0,5·ρ·CdA in kg/m (Auflösung 0,01)
     */
    fun setSimulation(windMs: Double, gradePct: Double, crr: Double, cwKgM: Double): ByteArray {
        val wind = (windMs * 1000.0).roundToInt().coerceIn(-32768, 32767)
        val grade = (gradePct * 100.0).roundToInt().coerceIn(-32768, 32767)
        val roll = (crr * 10000.0).roundToInt().coerceIn(0, 255)
        val drag = (cwKgM * 100.0).roundToInt().coerceIn(0, 255)
        return byteArrayOf(
            OP_SET_SIMULATION.toByte(),
            (wind and 0xFF).toByte(), ((wind shr 8) and 0xFF).toByte(),
            (grade and 0xFF).toByte(), ((grade shr 8) and 0xFF).toByte(),
            roll.toByte(), drag.toByte(),
        )
    }

    fun parseControlPointResponse(bytes: ByteArray): ControlPointResponse? {
        if (bytes.size < 3 || (bytes[0].toInt() and 0xFF) != OP_RESPONSE) return null
        return ControlPointResponse(bytes[1].toInt() and 0xFF, bytes[2].toInt() and 0xFF)
    }

    fun parseFeatures(bytes: ByteArray): FtmsFeatures? {
        if (bytes.size < 8) return null
        val r = ByteReader(bytes)
        return FtmsFeatures(r.u32(), r.u32())
    }

    fun parsePowerRange(bytes: ByteArray): PowerRange? {
        if (bytes.size < 6) return null
        val r = ByteReader(bytes)
        return PowerRange(r.s16(), r.s16(), r.u16())
    }

    fun parseStatus(bytes: ByteArray): FtmsStatus? {
        if (bytes.isEmpty()) return null
        return when (val op = bytes[0].toInt() and 0xFF) {
            0x01 -> FtmsStatus.Reset
            0x02 -> FtmsStatus.StoppedOrPaused
            0x04 -> FtmsStatus.StartedOrResumed
            0x08 -> if (bytes.size >= 3) FtmsStatus.TargetPowerChanged(ByteReader(bytes, 1).s16()) else FtmsStatus.Other(op)
            0xFF -> FtmsStatus.ControlPermissionLost
            else -> FtmsStatus.Other(op)
        }
    }
}

/** Messwert des Cycling Power Service (0x2A63). */
data class CyclingPowerMeasurement(
    val powerW: Int,
    /** kumulierte Kurbelumdrehungen (uint16, läuft über) */
    val crankRevolutions: Int? = null,
    /** Zeit des letzten Kurbelereignisses in 1/1024 s (uint16, läuft über) */
    val crankEventTime: Int? = null,
)

/** Dekodierung des Cycling Power Service als Rückfall bzw. Ergänzung zu FTMS. */
object CyclingPowerCodec {

    fun parseMeasurement(bytes: ByteArray): CyclingPowerMeasurement? {
        if (bytes.size < 4) return null
        val r = ByteReader(bytes)
        val flags = r.u16()
        val power = r.s16()
        fun bit(n: Int) = flags and (1 shl n) != 0
        if (bit(0)) { if (!r.has(1)) return CyclingPowerMeasurement(power); r.skip(1) } // Pedal Power Balance
        if (bit(2)) { if (!r.has(2)) return CyclingPowerMeasurement(power); r.skip(2) } // Accumulated Torque
        if (bit(4)) { if (!r.has(6)) return CyclingPowerMeasurement(power); r.skip(6) } // Wheel Revolution Data
        if (bit(5) && r.has(4)) {
            return CyclingPowerMeasurement(power, crankRevolutions = r.u16(), crankEventTime = r.u16())
        }
        return CyclingPowerMeasurement(power)
    }

    /**
     * Trittfrequenz aus zwei aufeinanderfolgenden Messwerten; beide Zähler laufen bei 65536 über.
     *
     * @return rpm oder `null`, wenn seit dem letzten Wert kein neues Kurbelereignis vorliegt
     */
    fun cadenceRpm(previous: CyclingPowerMeasurement, current: CyclingPowerMeasurement): Double? {
        val r0 = previous.crankRevolutions ?: return null
        val t0 = previous.crankEventTime ?: return null
        val r1 = current.crankRevolutions ?: return null
        val t1 = current.crankEventTime ?: return null
        val revs = (r1 - r0) and 0xFFFF
        val ticks = (t1 - t0) and 0xFFFF
        if (ticks == 0 || revs == 0) return null
        return revs * 60.0 * 1024.0 / ticks
    }
}
