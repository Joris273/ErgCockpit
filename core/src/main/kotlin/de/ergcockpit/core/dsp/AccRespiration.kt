package de.ergcockpit.core.dsp

import kotlin.math.floor

/**
 * Sammelt die Beschleunigungswerte des Brustgurts auf einem 10-Hz-Raster und schätzt daraus die Atemfrequenz
 * über die letzten [windowSeconds] Sekunden ([AccRespirationEstimator]).
 *
 * Die Zeit eines Samples ergibt sich aus der Ankunftszeit des Pakets (= letztes Sample) und der Abtastrate;
 * Funk-Schwankungen von einigen zehn Millisekunden sind für das Atemband (unter 1 Hz) belanglos.
 */
class AccRespiration(
    private val windowSeconds: Int = 60,
    /** ältere Werte als das werden verworfen */
    private val keepSeconds: Int = 90,
) {
    private val cellMs = (1000.0 / AccRespirationEstimator.GRID_HZ).toLong()
    private val capacity = (keepSeconds * AccRespirationEstimator.GRID_HZ).toInt()
    private val cells = LongArray(capacity)
    private val xs = DoubleArray(capacity)
    private val ys = DoubleArray(capacity)
    private val zs = DoubleArray(capacity)
    private var head = 0
    private var size = 0

    private var openCell = Long.MIN_VALUE
    private var sx = 0.0
    private var sy = 0.0
    private var sz = 0.0
    private var count = 0

    /** Ankunftszeit des letzten Pakets */
    var lastDataMs: Long = Long.MIN_VALUE / 2
        private set

    /**
     * @param timeMs Zeit des letzten Samples
     * @param rateHz Abtastrate der Werte
     */
    fun add(timeMs: Long, rateHz: Int, x: IntArray, y: IntArray, z: IntArray) {
        val n = minOf(x.size, y.size, z.size)
        if (n == 0 || rateHz <= 0) return
        for (i in 0 until n) {
            val t = timeMs - ((n - 1 - i) * 1000.0 / rateHz)
            val cell = floor(t / cellMs).toLong()
            if (cell != openCell) {
                // Ein Paket, das zeitlich vor der offenen Zelle liegt (Funkstau), wird nicht zurückgeschrieben.
                if (cell < openCell) continue
                flush()
                openCell = cell
            }
            sx += x[i]
            sy += y[i]
            sz += z[i]
            count++
        }
        lastDataMs = timeMs
    }

    private fun flush() {
        if (count == 0) return
        val idx = (head + size) % capacity
        cells[idx] = openCell
        xs[idx] = sx / count
        ys[idx] = sy / count
        zs[idx] = sz / count
        if (size < capacity) size++ else head = (head + 1) % capacity
        sx = 0.0
        sy = 0.0
        sz = 0.0
        count = 0
    }

    /** Verwirft alles (z. B. nach einer Verbindungspause). */
    fun clear() {
        size = 0
        head = 0
        openCell = Long.MIN_VALUE
        count = 0
        sx = 0.0
        sy = 0.0
        sz = 0.0
    }

    /**
     * @return Atemzüge je Minute über die letzten [windowSeconds] s oder `null`, wenn Daten fehlen
     *   (Lücken über 10 %, keine Werte in den letzten 3 s) oder keine klare Atembewegung erkennbar ist
     */
    fun estimate(nowMs: Long, cadenceRpm: Double?): Double? {
        if (nowMs - lastDataMs > STALE_MS) return null
        val lastCell = floor(nowMs.toDouble() / cellMs).toLong() - 1
        val firstCell = lastCell - (windowSeconds * AccRespirationEstimator.GRID_HZ).toLong() + 1
        val n = (lastCell - firstCell + 1).toInt()
        val x = DoubleArray(n)
        val y = DoubleArray(n)
        val z = DoubleArray(n)
        val filled = BooleanArray(n)
        var have = 0
        for (k in 0 until size) {
            val idx = (head + k) % capacity
            val c = cells[idx]
            if (c < firstCell || c > lastCell) continue
            val j = (c - firstCell).toInt()
            x[j] = xs[idx]
            y[j] = ys[idx]
            z[j] = zs[idx]
            filled[j] = true
            have++
        }
        if (have < n * MIN_COVERAGE) return null
        // kleine Lücken mit dem vorigen Wert füllen (am Anfang mit dem ersten vorhandenen)
        val first = filled.indexOfFirst { it }
        if (first < 0) return null
        for (j in 0 until n) {
            if (filled[j]) continue
            val from = if (j == 0 || j <= first) first else j - 1
            x[j] = x[from]
            y[j] = y[from]
            z[j] = z[from]
        }
        return AccRespirationEstimator.estimate(x, y, z, cadenceRpm)
    }

    private companion object {
        const val STALE_MS = 3000L
        const val MIN_COVERAGE = 0.9
    }
}
