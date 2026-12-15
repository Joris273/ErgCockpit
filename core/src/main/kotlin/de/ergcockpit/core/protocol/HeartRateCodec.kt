package de.ergcockpit.core.protocol

/** Inhalt einer Heart-Rate-Measurement-Notification (0x2A37). */
data class HeartRateMeasurement(
    val bpm: Int,
    /** Hautkontakt laut Sensor; `null`, wenn der Sensor die Erkennung nicht unterstützt */
    val contactDetected: Boolean?,
    val energyExpendedKj: Int?,
    /** alle R-R-Intervalle des Pakets in ms, in Sendereihenfolge */
    val rrMs: List<Double>,
)

/** Dekodierung des Heart Rate Service. */
object HeartRateCodec {

    /** Die Rohwerte stehen in 1/1024 s im Paket. */
    const val RR_UNIT_MS = 1000.0 / 1024.0

    /**
     * Flags: Bit 0 = HF als uint16, Bit 1–2 = Kontaktstatus, Bit 3 = Energie enthalten,
     * Bit 4 = R-R-Intervalle enthalten (beliebig viele uint16 bis zum Paketende).
     */
    fun parse(bytes: ByteArray): HeartRateMeasurement? {
        if (bytes.size < 2) return null
        val r = ByteReader(bytes)
        val flags = r.u8()
        val bpm = if (flags and 0x01 != 0) {
            if (!r.has(2)) return null
            r.u16()
        } else {
            r.u8()
        }
        val contactSupported = flags and 0x04 != 0
        val contact = if (contactSupported) flags and 0x02 != 0 else null
        var energy: Int? = null
        if (flags and 0x08 != 0) {
            if (!r.has(2)) return null
            energy = r.u16()
        }
        val rr = ArrayList<Double>()
        if (flags and 0x10 != 0) {
            while (r.has(2)) rr.add(r.u16() * RR_UNIT_MS)
        }
        return HeartRateMeasurement(bpm, contact, energy, rr)
    }
}

/** Ein Datenpaket des Polar-PMD-Dienstes mit Roh-EKG. */
data class EcgFrame(
    /** Zeitstempel des letzten Samples in ns (Sensoruhr, Epoche 2000-01-01) */
    val sensorTimestampNs: Long,
    /** EKG-Samples in µV */
    val samplesUv: IntArray,
) {
    override fun equals(other: Any?): Boolean =
        other is EcgFrame && sensorTimestampNs == other.sensorTimestampNs && samplesUv.contentEquals(other.samplesUv)

    override fun hashCode(): Int = 31 * sensorTimestampNs.hashCode() + samplesUv.contentHashCode()
}

/** Antwort des PMD Control Point auf ein Kommando. */
data class PmdControlResponse(val opcode: Int, val measurementType: Int, val errorCode: Int) {
    val success: Boolean get() = errorCode == 0

    val errorText: String
        get() = when (errorCode) {
            0 -> "Erfolg"
            1 -> "Kommando nicht unterstützt"
            2 -> "Messart nicht unterstützt"
            3 -> "Einstellung nicht unterstützt"
            4 -> "ungültiger Parameter"
            5 -> "Messung läuft bereits"
            6 -> "ungültige Auflösung"
            7 -> "ungültige Abtastrate"
            8 -> "ungültiger Bereich"
            9 -> "ungültige MTU"
            else -> "Fehler $errorCode"
        }
}

/**
 * Polar Measurement Data: Roh-EKG des H10 mit 130 Hz.
 *
 * Start über den Control Point, Daten über die Data-Characteristic: 1 Byte Messart (0 = EKG),
 * 8 Byte Zeitstempel (ns), 1 Byte Frame-Typ (0 = unkomprimiert), danach je Sample 3 Byte
 * vorzeichenbehaftet in µV.
 */
object PolarPmdCodec {

    const val SAMPLE_RATE_HZ = 130
    const val TYPE_ECG = 0x00
    private const val OP_GET_SETTINGS = 0x01
    private const val OP_START = 0x02
    private const val OP_STOP = 0x03
    private const val RESPONSE_MARKER = 0xF0

    /** Start des EKG-Streams: Abtastrate 130 Hz, Auflösung 14 Bit. */
    fun startEcg(): ByteArray = byteArrayOf(
        OP_START.toByte(), TYPE_ECG.toByte(),
        0x00, 0x01, 0x82.toByte(), 0x00, // Einstellung 0 (Abtastrate), ein Wert: 130
        0x01, 0x01, 0x0E, 0x00, // Einstellung 1 (Auflösung), ein Wert: 14
    )

    fun stopEcg(): ByteArray = byteArrayOf(OP_STOP.toByte(), TYPE_ECG.toByte())

    fun requestEcgSettings(): ByteArray = byteArrayOf(OP_GET_SETTINGS.toByte(), TYPE_ECG.toByte())

    fun parseControlResponse(bytes: ByteArray): PmdControlResponse? {
        if (bytes.size < 4 || (bytes[0].toInt() and 0xFF) != RESPONSE_MARKER) return null
        return PmdControlResponse(bytes[1].toInt() and 0xFF, bytes[2].toInt() and 0xFF, bytes[3].toInt() and 0xFF)
    }

    /**
     * @return der EKG-Frame oder `null`, wenn das Paket keine unkomprimierten EKG-Daten trägt
     */
    fun parseEcgFrame(bytes: ByteArray): EcgFrame? {
        if (bytes.size < 10) return null
        val r = ByteReader(bytes)
        if (r.u8() != TYPE_ECG) return null
        val timestamp = r.u64()
        val frameType = r.u8()
        if (frameType != 0x00) return null
        val count = r.remaining / 3
        val samples = IntArray(count) { r.s24() }
        return EcgFrame(timestamp, samples)
    }
}
