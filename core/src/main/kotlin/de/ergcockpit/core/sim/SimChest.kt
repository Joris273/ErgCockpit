package de.ergcockpit.core.sim

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Brustkorbbewegung für den simulierten Brustgurt: Schwerkraft je Achse, Atmung (Frequenz steigt mit der
 * Herzfrequenz, leicht nicht sinusförmig) und das Wiegen des Oberkörpers beim Treten (Kurbel- und Pedalfrequenz).
 */
class SimChest(seed: Long, private val rateHz: Int = 50) {
    private val random = Random(seed)
    private var breathPhase = 0.0
    private var crankPhase = 0.0

    /** Atemzüge je Minute, die das Modell gerade erzeugt (für Tests) */
    var breathsPerMin: Double = 14.0
        private set

    /**
     * Eine Sekunde Beschleunigung in mG.
     *
     * @return Achsen x, y, z mit je [rateHz] Werten
     */
    fun step(heartRate: Int?, cadenceRpm: Double?): Triple<IntArray, IntArray, IntArray> {
        breathsPerMin = (12.0 + 0.2 * ((heartRate ?: 70) - 70)).coerceIn(10.0, 45.0)
        val breathHz = breathsPerMin / 60.0
        val crankHz = (cadenceRpm ?: 0.0) / 60.0
        val x = IntArray(rateHz)
        val y = IntArray(rateHz)
        val z = IntArray(rateHz)
        for (i in 0 until rateHz) {
            breathPhase += 2 * PI * breathHz / rateHz
            crankPhase += 2 * PI * crankHz / rateHz
            val breath = sin(breathPhase) + 0.3 * sin(2 * breathPhase + 0.6)
            val sway = 25.0 * sin(crankPhase) + 12.0 * sin(2 * crankPhase + 1.1)
            x[i] = (60.0 + 6.0 * breath + sway + random.nextDouble(-4.0, 4.0)).roundToInt()
            y[i] = (-975.0 + 3.0 * breath + 0.5 * sway + random.nextDouble(-4.0, 4.0)).roundToInt()
            z[i] = (140.0 + 14.0 * breath + 0.3 * sway + random.nextDouble(-4.0, 4.0)).roundToInt()
        }
        return Triple(x, y, z)
    }
}
