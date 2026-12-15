package de.ergcockpit.core.domain

import kotlin.math.roundToInt

/**
 * Athletenprofil; die Werte kommen aus Intervals.icu oder aus den Einstellungen.
 *
 * @param powerZoneUpperPct Obergrenzen der Leistungszonen in % der FTP (letzte Zone nach oben offen)
 * @param hrZoneUpperBpm Obergrenzen der HF-Zonen in bpm (letzte Zone nach oben offen); leer =
 *   aus der Laktatschwellen-HF abgeleitet
 * @param sweetSpotMinPct untere Grenze des Sweet-Spot-Bands in % FTP (Intervals.icu führt es getrennt von
 *   den Leistungszonen; es überdeckt die obere Tempo- und die untere Schwellenzone)
 * @param sweetSpotMaxPct obere Grenze des Sweet-Spot-Bands in % FTP
 */
data class AthleteProfile(
    val ftpW: Int = 250,
    val maxHr: Int = 185,
    val lthr: Int = 165,
    val restingHr: Int = 50,
    val weightKg: Double = 75.0,
    val bikeKg: Double = 8.0,
    val powerZoneUpperPct: List<Int> = DEFAULT_POWER_ZONES_PCT,
    val hrZoneUpperBpm: List<Int> = emptyList(),
    val sweetSpotMinPct: Int = DEFAULT_SWEET_SPOT_MIN_PCT,
    val sweetSpotMaxPct: Int = DEFAULT_SWEET_SPOT_MAX_PCT,
) {
    /** Systemmasse für das Physikmodell */
    val systemMassKg: Double get() = weightKg + bikeKg

    /** wirksame HF-Zonengrenzen in bpm */
    val hrZones: List<Int>
        get() = hrZoneUpperBpm.ifEmpty { DEFAULT_HR_ZONES_PCT_LTHR.map { (lthr * it / 100.0).roundToInt() } }

    /** Leistungszone (1-basiert) für eine Leistung in W */
    fun powerZone(watts: Double): Int {
        if (ftpW <= 0) return 1
        val pct = 100.0 * watts / ftpW
        val index = powerZoneUpperPct.indexOfFirst { it >= 999 || pct <= it }
        return if (index < 0) powerZoneUpperPct.size + 1 else index + 1
    }

    /** HF-Zone (1-basiert) für eine Herzfrequenz in bpm */
    fun hrZone(bpm: Double): Int {
        val zones = hrZones
        val index = zones.indexOfFirst { it >= 999 || bpm <= it }
        return if (index < 0) zones.size + 1 else index + 1
    }

    companion object {
        /** Coggan-Zonen Z1..Z6, Z7 ist nach oben offen */
        val DEFAULT_POWER_ZONES_PCT = listOf(55, 75, 90, 105, 120, 150)

        /** Zonen nach Friel in % der Laktatschwellen-HF, Z1..Z6, Z7 offen */
        val DEFAULT_HR_ZONES_PCT_LTHR = listOf(81, 89, 93, 99, 102, 105)

        /** Sweet-Spot-Band wie in Intervals.icu voreingestellt */
        const val DEFAULT_SWEET_SPOT_MIN_PCT = 84
        const val DEFAULT_SWEET_SPOT_MAX_PCT = 97
    }
}

/** Einordnung eines DFA-a1-Werts für Anzeige und Farbe. */
enum class DfaBand {
    /** über 1,0: klar aerob */
    AEROBIC,

    /** 0,75 bis 1,0: Annäherung an die erste Schwelle */
    TRANSITION,

    /** 0,5 bis 0,75: zwischen den Schwellen */
    THRESHOLD,

    /** unter 0,5: oberhalb der zweiten Schwelle */
    SEVERE;

    companion object {
        fun of(alpha1: Double): DfaBand = when {
            alpha1 > 1.0 -> AEROBIC
            alpha1 >= 0.75 -> TRANSITION
            alpha1 >= 0.5 -> THRESHOLD
            else -> SEVERE
        }
    }
}
