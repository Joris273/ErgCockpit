package de.ergcockpit.core.physics

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Parameter des virtuellen Fahrwiderstandsmodells (windstill).
 *
 * @param massKg Systemmasse Fahrer + Rad
 * @param crr Rollwiderstandsbeiwert
 * @param cdA effektive Stirnfläche in m²
 * @param rho Luftdichte in kg/m³
 * @param drivetrainLoss Antriebsverlust als Anteil (0,02 = 2 %)
 */
data class PhysicsParams(
    val massKg: Double = 83.0,
    val crr: Double = 0.0040,
    val cdA: Double = 0.32,
    val rho: Double = 1.225,
    val drivetrainLoss: Double = 0.02,
) {
    init {
        require(massKg > 0.0) { "Masse muss positiv sein" }
        require(crr >= 0.0 && cdA >= 0.0 && rho >= 0.0) { "Widerstandsbeiwerte dürfen nicht negativ sein" }
        require(drivetrainLoss in 0.0..0.5) { "Antriebsverlust außerhalb 0..0,5" }
    }

    /** Leistung an der Kurbel, die [speedMs] auf einer Steigung von [gradePct] hält. */
    fun climbPowerW(speedMs: Double, gradePct: Double): Double {
        val force = massKg * SpeedModel.G * (gradePct / 100.0 + crr) + 0.5 * rho * cdA * speedMs * speedMs
        return force * speedMs / (1.0 - drivetrainLoss)
    }

    /** Steigung in %, auf der [watts] an der Kurbel gerade [speedMs] halten. */
    fun climbGradePct(watts: Double, speedMs: Double): Double {
        val climb = watts * (1.0 - drivetrainLoss) / speedMs - 0.5 * rho * cdA * speedMs * speedMs
        return 100.0 * (climb / (massKg * SpeedModel.G) - crr)
    }
}

/**
 * Deterministisches Geschwindigkeitsmodell über die kinetische Energie.
 *
 * Die Energiebilanz wird je Teilschritt fortgeschrieben; dadurch gibt es bei v = 0
 * keine Division (anders als bei a = P / (m·v)) und das Ausrollen ergibt sich von selbst.
 */
class SpeedModel(
    var params: PhysicsParams = PhysicsParams(),
    private val substepSeconds: Double = 0.25,
) {
    /** aktuelle Geschwindigkeit in m/s */
    var speed: Double = 0.0
        private set

    /** kumulierte Distanz in m */
    var distance: Double = 0.0
        private set

    init {
        require(substepSeconds > 0.0) { "Teilschritt muss positiv sein" }
    }

    fun reset(speedMs: Double = 0.0, distanceM: Double = 0.0) {
        speed = max(0.0, speedMs)
        distance = max(0.0, distanceM)
    }

    /** Fahrwiderstandsleistung in W bei Geschwindigkeit [v] in m/s. */
    fun resistPower(v: Double): Double {
        val p = params
        return p.crr * p.massKg * G * v + 0.5 * p.rho * p.cdA * v * v * v
    }

    /**
     * Schreibt das Modell um [dtSeconds] fort.
     *
     * @param measuredPowerW gemessene Leistung an der Kurbel; negative oder ungültige Werte zählen als 0
     * @return neue Geschwindigkeit in m/s
     */
    fun step(measuredPowerW: Double, dtSeconds: Double = 1.0): Double {
        if (dtSeconds <= 0.0 || dtSeconds.isNaN()) return speed
        val power = if (measuredPowerW.isFinite()) max(0.0, measuredPowerW) else 0.0
        val pEff = power * (1.0 - params.drivetrainLoss)
        val m = params.massKg
        var remaining = dtSeconds
        while (remaining > 1e-9) {
            val dt = if (remaining < substepSeconds) remaining else substepSeconds
            val eKin = max(0.0, 0.5 * m * speed * speed + (pEff - resistPower(speed)) * dt)
            speed = sqrt(2.0 * eKin / m)
            distance += speed * dt
            remaining -= dt
        }
        return speed
    }

    /** Stationäre Geschwindigkeit, bei der P_eff = P_resist(v) gilt (Bisektion). */
    fun steadyStateSpeed(measuredPowerW: Double): Double {
        val pEff = max(0.0, measuredPowerW) * (1.0 - params.drivetrainLoss)
        if (pEff <= 0.0) return 0.0
        var lo = 0.0
        var hi = 1.0
        while (resistPower(hi) < pEff && hi < 200.0) hi *= 2.0
        repeat(80) {
            val mid = 0.5 * (lo + hi)
            if (resistPower(mid) < pEff) lo = mid else hi = mid
        }
        return 0.5 * (lo + hi)
    }

    companion object {
        const val G = 9.80665
    }
}
