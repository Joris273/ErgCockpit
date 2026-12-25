package de.ergcockpit.core.diag

import de.ergcockpit.core.dsp.RrBeat
import de.ergcockpit.core.dsp.robust.AlphaWindow
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.TickResult
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID

/**
 * Zwischenwerte der Engine aus einer Sekunde, die nicht zur Anzeige gehören. Sie gehen nur ins
 * Diagnoseprotokoll (Einstellungen → Diagnose) und ändern nichts am Verhalten.
 *
 * @param rawHeartRate Puls, wie der Gurt ihn meldet (vor dem Störimpuls-Filter)
 * @param respirationMotion Atemfrequenz aus der Brustkorbbewegung (Median der gültigen Schätzungen) oder `null`
 * @param motionEstimates Zahl der gültigen Bewegungsschätzungen im Haltefenster
 * @param respirationRr Atemfrequenz aus den R-R-Intervallen oder `null`
 * @param alphaWindow vorläufiges α1-Fenster mit allen Kenngrößen, auch wenn es „ungültig“ ist
 * @param arrivedBeats alle in dieser Sekunde eingetroffenen Schläge, auch vor dem Start und in der Pause
 */
data class EngineProbe(
    val rawHeartRate: Int? = null,
    val hrRejected: Boolean = false,
    val heartAgeMs: Long? = null,
    val trainerAgeMs: Long? = null,
    val accFresh: Boolean = false,
    val respirationMotion: Double? = null,
    val motionEstimates: Int = 0,
    val respirationRr: Double? = null,
    val rmssdMs: Double? = null,
    val meanRrMs: Double? = null,
    val fastArtifactPct: Double? = null,
    val alphaWindow: AlphaWindow? = null,
    val alphaFinalCount: Int = 0,
    val arrivedBeats: List<RrBeat> = emptyList(),
)

/** Was die App zu einer Sekunde zusätzlich weiß (Verbindungen, Kommando, Gerät). */
data class TickExtras(
    /** monotone Systemlaufzeit in ms (unabhängig von der Uhrzeit) */
    val monoMs: Long,
    /** Verspätung des Takts gegenüber dem Sekundenraster in ms */
    val lateMs: Long,
    /** in dieser Sekunde an den Trainer gegebenes Kommando: `ERG <W>`, `FREI` oder leer */
    val command: String = "",
    /** Antwort des Trainers auf das letzte Kommando; `null`, solange keines gesendet wurde */
    val accepted: Boolean? = null,
    val trainerLink: LinkState = LinkState.DISCONNECTED,
    val heartLink: LinkState = LinkState.DISCONNECTED,
    val trainerRssi: Int? = null,
    val heartRssi: Int? = null,
    val heartBatteryPct: Int? = null,
    val tabletBatteryPct: Int? = null,
    val heapMb: Int? = null,
    /** das Zwischenspeichern in die Datenbank schlägt gerade fehl */
    val storageProblem: Boolean = false,
)

/**
 * Eine Zeile je Sekundentakt: Zustand der Engine, Zwischenwerte und Verbindungen. Trennzeichen `;`,
 * Dezimalpunkt, leere Zelle = kein Wert. Die Spalten stehen in [HEADER]; neue Spalten kommen ans Ende.
 */
object TickCsv {
    val HEADER: List<String> = listOf(
        "zeit_ms", "mono_ms", "takt_verzug_ms", "status", "fahrsekunde", "aufgezeichnet",
        "schritt", "schritt_s", "schritt_rest_s", "plan_w", "basis_w", "soll_w", "kommando", "trainer_bestaetigt",
        "bias_pct", "bias_w", "sanftanlauf",
        "leistung_w", "leistung_3s", "leistung_10s", "kadenz", "tempo_kmh", "distanz_km",
        "puls", "puls_roh", "puls_verworfen", "puls_glatt",
        "hrplus_an", "hrplus_aktiv", "hrplus_zustand", "hf_grenze", "hf_grenze_quelle", "hf_grenze_zone", "hr_eingriff_w",
        "dfa_waechter", "dfa_eingriff_w",
        "a1", "a1_qualitaet", "a1_gruende", "a1_roh", "a1_artefakte_pct", "a1_ausgeschlossen_pct",
        "a1_rhythmus_schlaege", "a1_rhythmus_dominanz", "a1_r2", "a1_endgueltige_fenster",
        "atmung", "atmung_quelle", "atmung_bewegung", "atmung_bewegung_n", "atmung_rr", "rmssd_ms", "rr_mittel_ms", "artefakte_schnell_pct",
        "rr_ms", "rr_artefakte",
        "trainer_frisch", "trainer_alter_ms", "gurt_frisch", "gurt_alter_ms", "ekg_frisch", "bewegung_frisch", "gefiltert",
        "trainer_verbindung", "gurt_verbindung", "trainer_rssi", "gurt_rssi", "gurt_akku", "tablet_akku", "speicher_mb", "speichern_gestoert",
        "np", "if", "tss", "kj", "runde", "marken", "ekg_ausschnitte", "ereignisse", "steigung_pct", "vorlauf_m_je_umdrehung", "vorlauf_startsteigung_pct", "vorlauf_erwartet_w",
    )

    val headerLine: String get() = HEADER.joinToString(";")

    fun row(nowMs: Long, result: TickResult, x: TickExtras): String {
        val s = result.state
        val p = s.player
        val probe = result.probe
        val w = probe.alphaWindow
        val lead = s.ftpTest?.lead
        val cells: List<Any?> = listOf(
            nowMs, x.monoMs, x.lateMs, s.status, s.sampleCount, result.sample != null,
            p?.stepIndex, p?.elapsedInStepS, p?.remainingInStepS, p?.planTargetW.f(1), s.baseTargetW, s.targetW, x.command, x.accepted,
            p?.biasPercent.f(1), p?.biasWatts.f(1), s.softStartActive,
            s.powerW, s.power3sW.f(1), s.power10sW.f(1), s.cadenceRpm, s.speedKmh.f(2), s.distanceKm.f(4),
            s.heartRate, probe.rawHeartRate, probe.hrRejected, s.smoothedHr.f(1),
            s.hrPlusEnabled, s.hrPlusActive, s.hrPlusState, s.hrLimitBpm, s.hrLimitSource, s.hrLimitZone, s.hrReductionW,
            s.dfaGuardState, s.dfaReductionW,
            s.alpha1.f(3), s.alpha1Quality, s.alpha1Reasons.joinToString(" | ") { it.text() }, w?.alpha1.f(3), w?.artifactPct.f(1), w?.excludedPct.f(1),
            w?.rhythm?.beatsPerCycle.f(2), w?.rhythm?.dominance.f(3), w?.r2.f(3), probe.alphaFinalCount,
            s.respirationRate.f(1), if (s.respirationRate == null) "" else if (s.respirationFromMotion) "Bewegung" else "RR",
            probe.respirationMotion.f(1), probe.motionEstimates, probe.respirationRr.f(1), probe.rmssdMs.f(1), probe.meanRrMs.f(1), probe.fastArtifactPct.f(1),
            probe.arrivedBeats.joinToString(" ") { it.rrMs.f(1) }, probe.arrivedBeats.count { it.isArtifact },
            s.trainerFresh, probe.trainerAgeMs, s.heartFresh, probe.heartAgeMs, s.ecgFresh, probe.accFresh, s.filteredRecently,
            x.trainerLink, x.heartLink, x.trainerRssi, x.heartRssi, x.heartBatteryPct, x.tabletBatteryPct, x.heapMb, x.storageProblem,
            s.normalizedPowerW.f(1), s.intensityFactor.f(3), s.tss.f(1), s.workKj.f(2), s.lapIndex, s.markerCount, s.snapshotCount,
            result.events.joinToString(" | ") { it.toString() }, s.gradePct.f(1), lead?.developmentM.f(2), lead?.startGradePct.f(1), lead?.expectedW,
        )
        check(cells.size == HEADER.size) { "Spaltenzahl ${cells.size} ≠ Kopf ${HEADER.size}" }
        return cells.joinToString(";") { cell(it) }
    }

    /** Text einer Zelle: Wahrheitswerte als 1/0, Trenn- und Zeilenzeichen im Text entschärft. */
    fun cell(value: Any?): String = when (value) {
        null -> ""
        is Boolean -> if (value) "1" else "0"
        is String -> value.replace(';', ',').replace('\n', ' ').replace('\r', ' ')
        else -> cell(value.toString())
    }

    private fun Double?.f(digits: Int): String = if (this == null || !isFinite()) "" else String.format(Locale.ROOT, "%.${digits}f", this)
}

/** Ein empfangenes Rohpaket (Notification oder Indication) einer Verbindung. */
class RawPacket(val timeMs: Long, val source: Int, val characteristic: UUID, val value: ByteArray)

/**
 * Binärprotokoll aller empfangenen Pakete von Trainer und Gurt, unverändert wie vom Gerät gesendet.
 *
 * Datei: 8 Byte Kennung [MAGIC], danach je Paket (Little Endian): Ankunftszeit int64 ms, Quelle uint8
 * ([SOURCE_TRAINER]/[SOURCE_HEART]), Characteristic-UUID als zwei int64 (höherwertige, dann niederwertige Hälfte),
 * Länge uint16, Nutzdaten.
 */
object RawPacketLog {
    val MAGIC: ByteArray = "ERGRAW1\n".toByteArray(Charsets.US_ASCII)
    const val SOURCE_TRAINER = 1
    const val SOURCE_HEART = 2
    private const val HEADER_BYTES = 8 + 1 + 16 + 2
    private const val MAX_PAYLOAD = 0xFFFF

    fun encode(timeMs: Long, source: Int, characteristic: UUID, value: ByteArray): ByteArray {
        val n = minOf(value.size, MAX_PAYLOAD)
        val buf = ByteBuffer.allocate(HEADER_BYTES + n).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(timeMs)
        buf.put(source.toByte())
        buf.putLong(characteristic.mostSignificantBits)
        buf.putLong(characteristic.leastSignificantBits)
        buf.putShort(n.toShort())
        buf.put(value, 0, n)
        return buf.array()
    }

    fun write(out: OutputStream, timeMs: Long, source: Int, characteristic: UUID, value: ByteArray) =
        out.write(encode(timeMs, source, characteristic, value))

    /** Liest eine Datei; ein abgeschnittenes letztes Paket (Absturz) wird übergangen. */
    fun read(input: InputStream): List<RawPacket> {
        val data = DataInputStream(input)
        val magic = ByteArray(MAGIC.size)
        try {
            data.readFully(magic)
        } catch (e: EOFException) {
            return emptyList()
        }
        require(magic.contentEquals(MAGIC)) { "kein Rohpaket-Protokoll" }
        val out = ArrayList<RawPacket>()
        val head = ByteArray(HEADER_BYTES)
        while (true) {
            try {
                data.readFully(head)
                val buf = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val time = buf.long
                val source = buf.get().toInt() and 0xFF
                val uuid = UUID(buf.long, buf.long)
                val value = ByteArray(buf.short.toInt() and 0xFFFF)
                data.readFully(value)
                out += RawPacket(time, source, uuid, value)
            } catch (e: EOFException) {
                return out
            }
        }
    }
}
