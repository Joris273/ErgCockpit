package de.ergcockpit.core.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Einstellungen der HRV-Nebenauswertung (Atemfrequenz aus R-R, RMSSD). DFA α1 rechnet
 * [de.ergcockpit.core.dsp.robust.RobustDfaStream] mit eigener Konfiguration.
 *
 * @param windowSeconds Fenster für die Artefaktrate, die die Atemschätzung freigibt
 * @param unreliableArtifactPct ab dieser Artefaktrate (schneller Detektor) entfällt die Atemschätzung aus R-R
 * @param respirationWindowSeconds Fenster für die Atemfrequenz
 */
data class HrvConfig(
    val windowSeconds: Int = 120,
    val unreliableArtifactPct: Double = 5.0,
    val respirationWindowSeconds: Int = 60,
)

/** Ergebnis einer Neuberechnung über das gleitende Fenster. */
data class HrvSnapshot(
    val timeMs: Long,
    /** Anteil vom schnellen Detektor markierter Intervalle im Fenster in Prozent */
    val artifactPct: Double,
    val artifactCount: Int,
    val beatCount: Int,
    /** Atemzüge je Minute oder `null` */
    val respirationRate: Double?,
    val rmssdMs: Double?,
    val meanRrMs: Double?,
)

/**
 * Nimmt R-R-Intervalle entgegen, markiert Artefakte mit dem schnellen Detektor (Auslöser für EKG-Ausschnitte,
 * Filter der Atemschätzung) und berechnet auf Anforderung Artefaktrate, Atemfrequenz und RMSSD.
 *
 * Alle Rohwerte bleiben erhalten; [addPacket] gibt jeden Schlag samt Markierung zurück, damit
 * der Aufrufer ihn unverändert speichern kann.
 */
class HrvAnalyzer(var config: HrvConfig = HrvConfig()) {

    private val detector = RrArtifactDetector()
    private val beats = ArrayDeque<RrBeat>()
    /** ungerundet, sonst summiert sich das Abschneiden auf ganze ms zu etwa 1,8 s je Stunde (Befund N1) */
    private var lastBeatTimeMs: Double? = null
    /** zuletzt ausgegebener Zeitstempel; die Zeitstempel fallen nie (Befund H1) */
    private var lastStampMs = Long.MIN_VALUE

    /** Zahl aller bisher gesehenen Intervalle */
    var totalBeats: Int = 0
        private set

    /** Zahl aller bisher markierten Intervalle */
    var totalArtifacts: Int = 0
        private set

    fun reset() {
        detector.reset()
        beats.clear()
        lastBeatTimeMs = null
        lastStampMs = Long.MIN_VALUE
        totalBeats = 0
        totalArtifacts = 0
    }

    /**
     * Verarbeitet ein Sensorpaket mit einem oder mehreren R-R-Intervallen.
     *
     * Die Schlagzeiten werden aus der Intervallfolge fortgeschrieben und an die Ankunftszeit gebunden: Der letzte
     * Schlag eines Pakets liegt nie nach der Ankunft und höchstens [MAX_LAG_MS] davor. Weicht die Summe der
     * Intervalle von der Telefonuhr ab, wird je Paket nur um den Überstand nachgeführt; früher liefen die Zeiten in
     * einer Stunde bis 2,5 s weg und sprangen dann (Befund N1). Nach einer Verbindungslücke setzt die Zeit in
     * einem Schritt neu auf.
     *
     * @param arrivalMs Ankunftszeit des Pakets
     * @param rrMs Intervalle in der Reihenfolge des Pakets
     */
    fun addPacket(arrivalMs: Long, rrMs: List<Double>): List<RrBeat> {
        if (rrMs.isEmpty()) return emptyList()
        val total = rrMs.sum()
        var t = lastBeatTimeMs ?: (arrivalMs - total)
        val lag = arrivalMs - (t + total)
        when {
            lag < 0.0 -> t += lag
            lag > RESYNC_MS -> t = arrivalMs - total // Verbindungslücke: neu aufsetzen
            lag > MAX_LAG_MS -> t += lag - MAX_LAG_MS
        }
        val out = ArrayList<RrBeat>(rrMs.size)
        for (rr in rrMs) {
            t += if (rr.isFinite()) rr else 0.0
            // Befund H1: Wird der Paketanfang zurückgezogen (dicht folgende Pakete, defekter Höchstwert 65535/1024 s),
            // darf kein Schlag vor dem vorigen liegen; sonst sortieren Endauswertung und FIT die Schläge um.
            val stamp = max(t.toLong(), lastStampMs)
            lastStampMs = stamp
            val beat = RrBeat(stamp, rr, detector.classify(rr))
            beats.addLast(beat)
            out.add(beat)
            totalBeats++
            if (beat.isArtifact) totalArtifacts++
        }
        lastBeatTimeMs = t
        trim(arrivalMs)
        return out
    }

    /** Berechnet die Kennwerte über das Fenster, das bei [nowMs] endet. */
    fun compute(nowMs: Long): HrvSnapshot {
        trim(nowMs)
        val cfg = config
        val windowStart = nowMs - cfg.windowSeconds * 1000L
        val inWindow = beats.filter { it.timeMs > windowStart }
        val artifacts = inWindow.count { it.isArtifact }
        val clean = inWindow.filter { !it.isArtifact }
        val artifactPct = if (inWindow.isEmpty()) 0.0 else 100.0 * artifacts / inWindow.size
        val cleanRr = DoubleArray(clean.size) { clean[it].rrMs }

        val respStart = nowMs - cfg.respirationWindowSeconds * 1000L
        val respBeats = clean.filter { it.timeMs > respStart }
        val respiration = if (artifactPct <= cfg.unreliableArtifactPct && respBeats.size >= 30) {
            RespirationEstimator.estimate(
                DoubleArray(respBeats.size) { respBeats[it].timeMs / 1000.0 },
                DoubleArray(respBeats.size) { respBeats[it].rrMs },
            )
        } else {
            null
        }

        return HrvSnapshot(
            timeMs = nowMs,
            artifactPct = artifactPct,
            artifactCount = artifacts,
            beatCount = inWindow.size,
            respirationRate = respiration,
            rmssdMs = rmssd(cleanRr),
            meanRrMs = if (cleanRr.isNotEmpty()) cleanRr.average() else null,
        )
    }

    private fun rmssd(rr: DoubleArray): Double? {
        if (rr.size < 10) return null
        var sum = 0.0
        for (i in 1 until rr.size) {
            val d = rr[i] - rr[i - 1]
            sum += d * d
        }
        return sqrt(sum / (rr.size - 1))
    }

    private fun trim(nowMs: Long) {
        val keepFrom = nowMs - (config.windowSeconds + 10) * 1000L
        while (beats.isNotEmpty() && beats.first().timeMs < keepFrom) beats.removeFirst()
    }

    private companion object {
        /** so lange darf der letzte Schlag eines Pakets vor dessen Ankunft liegen (Sendetakt etwa 1 s + Funkweg) */
        const val MAX_LAG_MS = 1500.0

        /** größerer Rückstand = Verbindungslücke */
        const val RESYNC_MS = 2000.0
    }
}
