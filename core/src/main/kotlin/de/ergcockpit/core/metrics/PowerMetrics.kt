package de.ergcockpit.core.metrics

import kotlin.math.pow

/** Gleitender Mittelwert über die letzten [size] Werte. */
class RollingMean(private val size: Int) {
    private val values = ArrayDeque<Double>()
    private var sum = 0.0

    val count: Int get() = values.size
    val isFull: Boolean get() = values.size >= size
    val mean: Double? get() = if (values.isEmpty()) null else sum / values.size

    fun add(value: Double): Double {
        values.addLast(value)
        sum += value
        if (values.size > size) sum -= values.removeFirst()
        return sum / values.size
    }

    fun clear() {
        values.clear()
        sum = 0.0
    }
}

/**
 * Laufende Leistungskennzahlen einer Einheit im Sekundentakt: Durchschnitt, Normalized Power,
 * Intensity Factor, TSS und Arbeit.
 *
 * Normalized Power nach Coggan: gleitender 30-s-Mittelwert, vierte Potenz, Mittel, vierte Wurzel.
 * Vor Ablauf der ersten 30 s gibt es keinen Wert.
 */
class PowerMetrics(var ftpW: Int) {
    private val window = RollingMean(30)
    private var fourthPowerSum = 0.0
    private var fourthPowerCount = 0
    private var powerSum = 0.0

    var seconds: Int = 0
        private set
    var maxPowerW: Double = 0.0
        private set

    /** Nimmt die Leistung einer Sekunde auf; fehlende Werte zählen als 0 W. */
    fun add(powerW: Double?) {
        val p = if (powerW != null && powerW.isFinite() && powerW > 0.0) powerW else 0.0
        seconds++
        powerSum += p
        if (p > maxPowerW) maxPowerW = p
        val rolling = window.add(p)
        if (window.isFull) {
            fourthPowerSum += rolling.pow(4)
            fourthPowerCount++
        }
    }

    val avgPowerW: Double? get() = if (seconds > 0) powerSum / seconds else null

    val normalizedPowerW: Double?
        get() = if (fourthPowerCount > 0) (fourthPowerSum / fourthPowerCount).pow(0.25) else null

    val intensityFactor: Double?
        get() = normalizedPowerW?.takeIf { ftpW > 0 }?.let { it / ftpW }

    val tss: Double?
        get() {
            val np = normalizedPowerW ?: return null
            if (ftpW <= 0) return null
            val intensity = np / ftpW
            return seconds * np * intensity / (ftpW * 3600.0) * 100.0
        }

    val workKj: Double get() = powerSum / 1000.0
}

/**
 * Aerobe Entkopplung (Pw:Hr): Vergleich der Effizienz (Leistung je Herzschlag) der ersten mit
 * der zweiten Hälfte. Positive Werte bedeuten, dass die HF bei gleicher Leistung gestiegen ist.
 */
object Decoupling {

    const val MIN_SECONDS = 600

    /**
     * @param powerW Leistung je Sekunde
     * @param hr Herzfrequenz je Sekunde; Sekunden ohne gültige HF (≤ 0 oder NaN) werden ausgelassen
     * @return Entkopplung in Prozent oder `null`, wenn zu wenig Daten vorliegen
     */
    fun percent(powerW: DoubleArray, hr: DoubleArray, minSeconds: Int = MIN_SECONDS): Double? {
        val n = minOf(powerW.size, hr.size)
        val valid = (0 until n).filter { hr[it].isFinite() && hr[it] > 0.0 && powerW[it].isFinite() }
        if (valid.size < minSeconds) return null
        val half = valid.size / 2
        val first = efficiency(valid.subList(0, half), powerW, hr) ?: return null
        val second = efficiency(valid.subList(half, valid.size), powerW, hr) ?: return null
        if (first <= 0.0) return null
        return (first - second) / first * 100.0
    }

    private fun efficiency(indices: List<Int>, powerW: DoubleArray, hr: DoubleArray): Double? {
        if (indices.isEmpty()) return null
        var p = 0.0
        var h = 0.0
        for (i in indices) {
            p += powerW[i].coerceAtLeast(0.0)
            h += hr[i]
        }
        return if (h > 0.0) p / h else null
    }
}
