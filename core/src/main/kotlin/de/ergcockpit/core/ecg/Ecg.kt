package de.ergcockpit.core.ecg

import de.ergcockpit.core.dsp.RrBeat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Anlass eines automatisch gespeicherten EKG-Ausschnitts. */
enum class SnapshotReason { RR_ARTIFACT, HR_JUMP, MANUAL }

/**
 * Zehn Sekunden Roh-EKG um ein Ereignis, mit Kontext aus der Fahrt.
 *
 * @param startMs Zeit des ersten Samples (Epochenzeit in ms)
 * @param samplesUv Roh-EKG in µV
 * @param beats R-R-Intervalle im Ausschnitt samt Artefakt-Markierung
 */
class EcgSnapshot(
    val eventTimeMs: Long,
    val startMs: Long,
    val sampleRateHz: Int,
    val samplesUv: IntArray,
    val reason: SnapshotReason,
    val powerW: Int?,
    val heartRate: Int?,
    val beats: List<RrBeat>,
) {
    val durationMs: Long get() = samplesUv.size * 1000L / sampleRateHz

    /** CSV zur externen Analyse: Zeit in ms relativ zum Ereignis und Spannung in µV. */
    fun toCsv(): String {
        val sb = StringBuilder("time_ms;ecg_uV\n")
        val offset = startMs - eventTimeMs
        for (i in samplesUv.indices) {
            sb.append(offset + i * 1000L / sampleRateHz).append(';').append(samplesUv[i]).append('\n')
        }
        return sb.toString()
    }
}

/**
 * Ringpuffer für das Roh-EKG. Die Samples bekommen ihre Zeit aus einem fortlaufenden Zähler;
 * weicht dieser mehr als eine halbe Sekunde von der Ankunftszeit ab (Verbindungslücke), wird
 * neu aufgesetzt.
 */
class EcgRingBuffer(val sampleRateHz: Int = 130, seconds: Int = 20) {
    private val capacity = sampleRateHz * seconds
    private val buffer = IntArray(capacity)
    private var written = 0L
    private var anchorMs = 0L
    private var anchorIndex = 0L
    private var anchored = false

    /** Zeit des jüngsten Samples oder `null`, solange der Puffer leer ist */
    val latestMs: Long? get() = if (written == 0L) null else timeOf(written - 1)

    val size: Int get() = min(written, capacity.toLong()).toInt()

    fun clear() {
        written = 0
        anchored = false
    }

    /** Hängt einen Frame an; sein letztes Sample liegt bei [arrivalMs]. */
    fun add(samples: IntArray, arrivalMs: Long) {
        if (samples.isEmpty()) return
        val expectedLast = if (anchored) timeOf(written + samples.size - 1) else arrivalMs
        if (!anchored || abs(expectedLast - arrivalMs) > RESYNC_MS) {
            anchorIndex = written + samples.size - 1
            anchorMs = arrivalMs
            anchored = true
        }
        for (v in samples) {
            buffer[(written % capacity).toInt()] = v
            written++
        }
    }

    private fun timeOf(index: Long): Long = anchorMs + (index - anchorIndex) * 1000L / sampleRateHz

    /**
     * Ausschnitt zwischen zwei Zeitpunkten.
     *
     * @return (Zeit des ersten Samples, Samples) oder `null`, wenn der Bereich nicht (mehr) im Puffer liegt
     */
    fun slice(fromMs: Long, toMs: Long): Pair<Long, IntArray>? {
        if (written == 0L || toMs <= fromMs) return null
        val oldest = max(0L, written - capacity)
        val perMs = sampleRateHz / 1000.0
        var first = anchorIndex + Math.round((fromMs - anchorMs) * perMs)
        var last = anchorIndex + Math.round((toMs - anchorMs) * perMs)
        first = max(first, oldest)
        last = min(last, written - 1)
        if (last - first < sampleRateHz) return null
        val out = IntArray((last - first + 1).toInt()) { buffer[((first + it) % capacity).toInt()] }
        return timeOf(first) to out
    }

    private companion object {
        const val RESYNC_MS = 500L
    }
}

/**
 * Entscheidet, wann ein EKG-Ausschnitt gespeichert wird: fünf Sekunden vor bis fünf Sekunden
 * nach dem Ereignis, mit Mindestabstand und Obergrenze je Einheit, damit ein dauerhafter
 * Kontaktverlust den Speicher nicht flutet.
 */
class SnapshotTrigger(
    private val preMs: Long = 5000,
    private val postMs: Long = 5000,
    private val minGapMs: Long = 30_000,
    private val maxPerRide: Int = 60,
) {
    private class Pending(val timeMs: Long, val reason: SnapshotReason, val powerW: Int?, val heartRate: Int?)

    private var pending: Pending? = null
    private var lastEventMs = Long.MIN_VALUE / 2

    /** Zahl der gespeicherten Ausschnitte */
    var saved: Int = 0
        private set

    /** Zahl der wegen Mindestabstand oder Obergrenze übergangenen Ereignisse */
    var suppressed: Int = 0
        private set

    fun reset() {
        pending = null
        lastEventMs = Long.MIN_VALUE / 2
        saved = 0
        suppressed = 0
    }

    /** Meldet ein Ereignis; `true`, wenn dafür ein Ausschnitt vorgemerkt wurde. */
    fun onEvent(timeMs: Long, reason: SnapshotReason, powerW: Int?, heartRate: Int?): Boolean {
        val limited = reason != SnapshotReason.MANUAL &&
            (timeMs - lastEventMs < minGapMs || saved + (if (pending != null) 1 else 0) >= maxPerRide)
        if (pending != null || limited) {
            suppressed++
            return false
        }
        pending = Pending(timeMs, reason, powerW, heartRate)
        lastEventMs = timeMs
        return true
    }

    /** Liefert den vorgemerkten Ausschnitt, sobald die Nachlaufzeit im Puffer liegt. */
    fun poll(nowMs: Long, buffer: EcgRingBuffer, beats: List<RrBeat>): EcgSnapshot? {
        val p = pending ?: return null
        val latest = buffer.latestMs
        val ready = latest != null && latest >= p.timeMs + postMs
        // Bleibt das EKG aus, wird nach einer Karenzzeit gespeichert, was da ist – oder verworfen.
        if (!ready && nowMs < p.timeMs + postMs + GRACE_MS) return null
        pending = null
        val slice = buffer.slice(p.timeMs - preMs, p.timeMs + postMs) ?: return null
        val (start, samples) = slice
        val end = start + samples.size * 1000L / buffer.sampleRateHz
        saved++
        return EcgSnapshot(
            eventTimeMs = p.timeMs,
            startMs = start,
            sampleRateHz = buffer.sampleRateHz,
            samplesUv = samples,
            reason = p.reason,
            powerW = p.powerW,
            heartRate = p.heartRate,
            beats = beats.filter { it.timeMs in start..end },
        )
    }

    private companion object {
        const val GRACE_MS = 3000L
    }
}

/**
 * Einfache R-Zacken-Erkennung für den EKG-Inspektor (Steilheit → Quadrat → gleitende Summe →
 * Schwelle mit Refraktärzeit), anschließend Verfeinerung auf das Betragsmaximum im Rohsignal.
 */
object RPeakDetector {

    /** @return Sample-Indizes der erkannten R-Zacken, aufsteigend */
    fun detect(samplesUv: IntArray, sampleRateHz: Int = 130): List<Int> {
        val n = samplesUv.size
        if (n < sampleRateHz) return emptyList()
        val window = max(3, (0.10 * sampleRateHz).toInt())
        val energy = DoubleArray(n)
        val squared = DoubleArray(n)
        for (i in 1 until n - 1) {
            val d = (samplesUv[i + 1] - samplesUv[i - 1]).toDouble()
            squared[i] = d * d
        }
        var sum = 0.0
        for (i in 0 until n) {
            sum += squared[i]
            if (i >= window) sum -= squared[i - window]
            energy[i] = sum
        }
        // Schwelle relativ zu den stärksten Ausschlägen; das 98. Perzentil ist robust gegen Einzelstörer.
        val sorted = energy.sortedArray()
        val reference = sorted[(0.98 * (n - 1)).toInt()]
        if (reference <= 0.0) return emptyList()
        val threshold = 0.30 * reference
        val refractory = (0.25 * sampleRateHz).toInt()
        val search = (0.06 * sampleRateHz).toInt()

        val peaks = ArrayList<Int>()
        var i = 1
        while (i < n - 1) {
            if (energy[i] > threshold && energy[i] >= energy[i - 1] && energy[i] >= energy[i + 1]) {
                // Energiemaximum in der Umgebung suchen, dann im Rohsignal verfeinern
                var best = i
                val until = min(n - 1, i + refractory / 2)
                for (j in i..until) if (energy[j] > energy[best]) best = j
                val center = best - window / 2
                val lo = max(0, center - search)
                val hi = min(n - 1, center + search)
                var peak = lo
                for (j in lo..hi) if (abs(samplesUv[j]) > abs(samplesUv[peak])) peak = j
                if (peaks.isEmpty() || peak - peaks.last() >= refractory) peaks.add(peak)
                i = best + refractory
            } else {
                i++
            }
        }
        return peaks
    }
}
