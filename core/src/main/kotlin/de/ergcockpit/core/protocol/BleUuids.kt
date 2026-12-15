package de.ergcockpit.core.protocol

import java.util.UUID

/** UUIDs der verwendeten GATT-Dienste und Characteristics. */
object BleUuids {
    /** Bildet aus einer 16-Bit-Kennung die volle Bluetooth-UUID. */
    fun short(id: Int): UUID = UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", id and 0xFFFF))

    /** 16-Bit-Kennung einer Bluetooth-Basis-UUID oder `null` bei herstellerspezifischer UUID. */
    fun shortOf(uuid: UUID): Int? {
        val base = short(0)
        val sameBase = uuid.leastSignificantBits == base.leastSignificantBits &&
            (uuid.mostSignificantBits and 0x0000FFFFFFFFL) == (base.mostSignificantBits and 0x0000FFFFFFFFL) &&
            (uuid.mostSignificantBits ushr 48) == 0L
        return if (sameBase) ((uuid.mostSignificantBits ushr 32) and 0xFFFF).toInt() else null
    }

    val CCC_DESCRIPTOR: UUID = short(0x2902)

    // Fitness Machine Service
    val FTMS_SERVICE: UUID = short(0x1826)
    val FTMS_FEATURE: UUID = short(0x2ACC)
    val FTMS_INDOOR_BIKE_DATA: UUID = short(0x2AD2)
    val FTMS_TRAINING_STATUS: UUID = short(0x2AD3)
    val FTMS_SUPPORTED_POWER_RANGE: UUID = short(0x2AD8)
    val FTMS_CONTROL_POINT: UUID = short(0x2AD9)
    val FTMS_STATUS: UUID = short(0x2ADA)

    // Cycling Power Service
    val CPS_SERVICE: UUID = short(0x1818)
    val CPS_MEASUREMENT: UUID = short(0x2A63)

    // Heart Rate Service
    val HRS_SERVICE: UUID = short(0x180D)
    val HRS_MEASUREMENT: UUID = short(0x2A37)

    // Battery Service
    val BATTERY_SERVICE: UUID = short(0x180F)
    val BATTERY_LEVEL: UUID = short(0x2A19)

    // Polar Measurement Data (herstellerspezifisch, von Polar dokumentiert)
    val PMD_SERVICE: UUID = UUID.fromString("fb005c80-02e7-f387-1cad-8acd2d8df0c8")
    val PMD_CONTROL_POINT: UUID = UUID.fromString("fb005c81-02e7-f387-1cad-8acd2d8df0c8")
    val PMD_DATA: UUID = UUID.fromString("fb005c82-02e7-f387-1cad-8acd2d8df0c8")
}

/** Kleiner Leser für Little-Endian-Felder in GATT-Paketen. */
internal class ByteReader(private val data: ByteArray, private var pos: Int = 0) {
    val remaining: Int get() = data.size - pos

    fun has(bytes: Int): Boolean = remaining >= bytes

    fun u8(): Int = data[pos++].toInt() and 0xFF

    fun u16(): Int {
        val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }

    fun s16(): Int = u16().toShort().toInt()

    fun u24(): Int {
        val v = (data[pos].toInt() and 0xFF) or
            ((data[pos + 1].toInt() and 0xFF) shl 8) or
            ((data[pos + 2].toInt() and 0xFF) shl 16)
        pos += 3
        return v
    }

    fun s24(): Int {
        val v = u24()
        return if (v and 0x800000 != 0) v or -0x1000000 else v
    }

    fun u32(): Long {
        val v = (data[pos].toLong() and 0xFF) or
            ((data[pos + 1].toLong() and 0xFF) shl 8) or
            ((data[pos + 2].toLong() and 0xFF) shl 16) or
            ((data[pos + 3].toLong() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun u64(): Long {
        var v = 0L
        for (i in 0 until 8) v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += 8
        return v
    }

    fun skip(bytes: Int) {
        pos += bytes
    }
}
