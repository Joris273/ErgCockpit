package de.ergcockpit.core.dsp

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Einstellungen der HRV-Auswertung.
 *
 * @param windowSeconds Länge des gleitenden Fensters für DFA a1
 * @param minCoverage Anteil des Fensters, der mit Schlägen belegt sein muss
 * @param warnArtifactPct ab dieser Artefaktrate warnt die Anzeige
 * @param unreliableArtifactPct ab dieser Artefaktrate gilt DFA a1 als unzuverlässig
 * @param smoothnessLambda Trendbereinigung vor der DFA (`null` = aus)
 * @param respirationWindowSeconds Fenster für die Atemfrequenz
 */
data class HrvConfig(
    val windowSeconds: Int = 120,
    val minCoverage: Double = 0.85,
    val warnArtifactPct: Double = 3.0,
    val unreliableArtifactPct: Double = 5.0,
    val smoothnessLambda: Double? = 500.0,
    val respirationWindowSeconds: Int = 60,
)

/** Ergebnis einer Neuberechnung über das gleitende Fenster. */
data class HrvSnapshot(
    val timeMs: Long,
    /** DFA a1 oder `null`, solange das Fenster nicht gefüllt ist */
    val alpha1: Double?,
    /** Anteil markierter Intervalle im Fenster in Prozent */
    val artifactPct: Double,
    val artifactCount: Int,
    val beatCount: Int,
    /** `false`, wenn die Artefaktrate über der Zuverlässigkeitsgrenze liegt */
    val reliable: Boolean,
    /** Atemzüge je Minute oder `null` */
    val respirationRate: Double?,
    val rmssdMs: Double?,
    val meanRrMs: Double?,
)

/**
 * Nimmt R-R-Intervalle entgegen, markiert Artefakte und berechnet auf Anforderung DFA a1,
 * Artefaktrate und Atemfrequenz über das gleitende Fenster.
 *
 * Alle Rohwerte bleiben erhalten; [addPacket] gibt jeden Schlag samt Markierung zurück, damit
 * der Aufrufer ihn unverändert speichern kann.
 */
class HrvAnalyzer(var config: HrvConfig = HrvConfig()) {

    private val detector = RrArtifactDetector()
    private val beats = ArrayDeque<RrBeat>()
    private var lastBeatTimeMs: Long? = null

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
        totalBeats = 0
        totalArtifacts = 0
    }

    /**
     * Verarbeitet ein Sensorpaket mit einem oder mehreren R-R-Intervallen.
     *
     * Die Schlagzeiten werden aus der Intervallfolge fortgeschrieben; weicht die so gezählte Zeit
     * mehr als zwei Sekunden von der Ankunftszeit ab (Verbindungslücke), wird neu aufgesetzt.
     *
     * @param arrivalMs Ankunftszeit des Pakets
     * @param rrMs Intervalle in der Reihenfolge des Pakets
     */
    fun addPacket(arrivalMs: Long, rrMs: List<Double>): List<RrBeat> {
        if (rrMs.isEmpty()) return emptyList()
        val total = rrMs.sum()
        var t = lastBeatTimeMs?.let { it.toDouble() } ?: (arrivalMs - total)
        if (abs(t + total - arrivalMs) > RESYNC_MS) t = arrivalMs - total
        val out = ArrayList<RrBeat>(rrMs.size)
        for (rr in rrMs) {
            t += if (rr.isFinite()) rr else 0.0
            val beat = RrBeat(t.toLong(), rr, detector.classify(rr))
            beats.addLast(beat)
            out.add(beat)
            totalBeats++
            if (beat.isArtifact) totalArtifacts++
        }
        lastBeatTimeMs = t.toLong()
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
        val reliable = artifactPct <= cfg.unreliableArtifactPct

        val cleanRr = DoubleArray(clean.size) { clean[it].rrMs }
        val covered = inWindow.sumOf { if (it.artifact == ArtifactType.OUT_OF_RANGE) 0.0 else it.rrMs } / 1000.0
        val filled = covered >= cfg.minCoverage * cfg.windowSeconds
        val alpha = if (filled) {
            Dfa1.alpha1(cleanRr, smoothnessLambda = cfg.smoothnessLambda).takeIf { it.isFinite() }
        } else {
            null
        }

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
            alpha1 = alpha,
            artifactPct = artifactPct,
            artifactCount = artifacts,
            beatCount = inWindow.size,
            reliable = reliable,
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
        const val RESYNC_MS = 2000.0
    }
}
