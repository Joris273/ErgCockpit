package de.ergcockpit.core.control

import de.ergcockpit.core.domain.AthleteProfile
import kotlin.math.min
import kotlin.math.roundToInt

/** Woher die gerade geltende HR+-Grenze stammt. */
enum class HrLimitSource {
    /** feste Grenze aus den Einstellungen */
    MANUAL,

    /** HF-Obergrenze des Workout-Schritts */
    WORKOUT,

    /** Obergrenze der HF-Zone, die zur Leistungszone des Schritts gehört */
    ZONE,

    /** Schritt oberhalb des VO2max-Bereichs: die Herzfrequenz ist zu träge für eine Grenze, HR+ ruht */
    NO_LIMIT,

    /** Erholungsabschnitt (Leistungszone 1): HR+ ruht, es gilt die reine ERG-Leistung */
    RECOVERY,
}

/**
 * Ergebnis der Zonen-Automatik für eine Sollleistung.
 *
 * @param powerZone Leistungszone 1..7 nach Coggan
 * @param sweetSpot die Sollleistung liegt im Sweet-Spot-Band
 * @param hrZone zugeordnete HF-Zone (1-basiert) oder `null` ohne Grenze
 * @param limitBpm Obergrenze für die Herzfrequenz oder `null` ohne Grenze
 * @param ceilingW oberer Rand des Leistungsbereichs, über den HR+ in diesem Schritt nicht anheben soll
 */
data class ZoneLimit(
    val powerZone: Int,
    val sweetSpot: Boolean,
    val hrZone: Int?,
    val limitBpm: Int?,
    val ceilingW: Double?,
)

/**
 * Ordnet der Sollleistung eines Abschnitts die Obergrenze der passenden Herzfrequenz-Zone zu.
 *
 * Grundlage ist, dass FTP und Laktatschwellen-HF (LTHR) dieselbe Belastung beschreiben: Die Leistung an
 * der Schwelle gehört zur HF an der Schwelle. Daraus folgt die Zuordnung der Leistungsbereiche zu den
 * HF-Zonen. Der Sweet-Spot ist bei Intervals.icu keine eigene Zone, sondern ein Band (voreingestellt
 * 84–97 % FTP) über der oberen Tempo- und der unteren Schwellenzone; als Belastung knapp unter der
 * Schwelle gehört er zur HF-Zone unter der Schwelle.
 *
 * | Leistung (% FTP)                  | 7 HF-Zonen (Friel)             | 5 HF-Zonen (Coggan)       |
 * |-----------------------------------|--------------------------------|---------------------------|
 * | Z1 Erholung, bis 55               | Z1 Recovery, bis 81 % LTHR     | Z1, bis 68 % LTHR         |
 * | Z2 Grundlage, bis 75              | Z2 Aerobic, bis 89 %           | Z2, bis 83 %              |
 * | Z3 Tempo unter dem Sweet-Spot     | Z3 Tempo, bis 93 %             | Z3, bis 94 %              |
 * | Sweet-Spot und Z4 unter 100       | Z4 SubThreshold, bis 99 %      | bis zur LTHR              |
 * | Z4 von 100 bis 105                | Z5a SuperThreshold, bis 102 %  | Z4, bis 105 %             |
 * | Z5 VO2max, bis 120                | Z5b Aerobic Capacity, bis 105 %| keine (Z5 ist offen)      |
 * | Z6/Z7 anaerob, Sprint             | keine                          | keine                     |
 *
 * Verwendet werden die Zonengrenzen aus dem Athletenprofil (Intervals.icu). Oberhalb des VO2max-Bereichs
 * gibt es bewusst keine Grenze: Die Herzfrequenz reagiert dort zu langsam, um die Belastung zu steuern
 * (auch Coggan nennt für diese Zonen keine HF-Vorgabe). Passen die Zonen des Profils zu keinem der beiden
 * Schemata, gelten die Friel-Prozentsätze der LTHR.
 */
object ZoneHrLimit {

    /** Schwelle zwischen „unter der Schwelle“ und „an/über der Schwelle“ in % FTP */
    private const val THRESHOLD_PCT = 100.0

    /** Toleranz gegen Rundungsreste, damit z. B. genau 90 % sicher zur unteren Zone zählt */
    private const val EPS = 1e-6

    private val COGGAN_POWER_PCT = listOf(55, 75, 90, 105, 120, 150)

    fun forTarget(athlete: AthleteProfile, targetW: Double): ZoneLimit {
        val ftp = athlete.ftpW
        if (ftp <= 0 || !targetW.isFinite()) return ZoneLimit(1, false, null, null, null)
        val pct = 100.0 * targetW / ftp
        val bounds = powerBounds(athlete)
        val index = bounds.indexOfFirst { pct <= it + EPS }
        val powerZone = if (index < 0) bounds.size + 1 else index + 1
        // Zone 6 und 7: keine HF-Grenze
        if (powerZone >= 6) return ZoneLimit(powerZone, false, null, null, null)

        val hr = hrBounds(athlete)
        val sevenZones = hr.size == 6
        fun result(sweetSpot: Boolean, hrZone: Int?, limit: Int?, ceilingPct: Double) =
            ZoneLimit(powerZone, sweetSpot, hrZone, limit, ftp * ceilingPct / 100.0)

        // VO2max
        if (powerZone == 5) {
            return if (sevenZones) result(false, 6, hr[5], bounds[4].toDouble()) else result(false, null, null, bounds[4].toDouble())
        }

        // Ab hier Z1..Z4. Der Bereich „knapp unter der Schwelle“ beginnt am Sweet-Spot, sonst an Zone 4.
        val sweet = sweetSpot(athlete, bounds)
        val subThreshold = powerZone == 4 || (sweet != null && pct >= sweet.start - EPS)
        return when {
            // an und über der Schwelle
            powerZone == 4 && pct >= THRESHOLD_PCT - EPS ->
                if (sevenZones) result(false, 5, hr[4], bounds[3].toDouble()) else result(false, 4, hr[3], bounds[3].toDouble())

            // Sweet-Spot und Zone 4 unter der Schwelle
            subThreshold -> {
                val inSweetSpot = sweet != null && pct <= sweet.endInclusive + EPS
                val ceilingPct = if (inSweetSpot) sweet!!.endInclusive else THRESHOLD_PCT
                // Mit fünf HF-Zonen reicht Z4 bis 105 % LTHR; unter der Schwelle gilt die LTHR selbst
                val limit = if (sevenZones) hr[3] else min(hr[3], athlete.lthr)
                result(inSweetSpot, 4, limit, ceilingPct)
            }

            // Z1 bis Z3 unterhalb des Sweet-Spots
            else -> {
                val zoneEnd = bounds[powerZone - 1].toDouble()
                result(false, powerZone, hr[powerZone - 1], if (sweet != null) min(zoneEnd, sweet.start) else zoneEnd)
            }
        }
    }

    /** Fünf Obergrenzen Z1..Z5 und eine sechste für Z6 in % FTP – aus dem Profil, sonst nach Coggan. */
    private fun powerBounds(athlete: AthleteProfile): List<Int> {
        val own = athlete.powerZoneUpperPct.filter { it in 1..998 }
        val ordered = own.zipWithNext().all { (a, b) -> a < b }
        return if (own.size == 6 && ordered) own else COGGAN_POWER_PCT
    }

    /**
     * Sweet-Spot-Band in % FTP oder `null`, wenn das Profil kein brauchbares Band nennt. Brauchbar heißt:
     * Es beginnt in der Tempozone und endet unter der Schwelle (Werte ab 100 % werden dort gekappt).
     */
    private fun sweetSpot(athlete: AthleteProfile, bounds: List<Int>): ClosedFloatingPointRange<Double>? {
        val from = athlete.sweetSpotMinPct.toDouble()
        val to = min(athlete.sweetSpotMaxPct.toDouble(), THRESHOLD_PCT - 0.001)
        if (from <= bounds[1] || from > bounds[2] || to <= from) return null
        return from..to
    }

    /**
     * Obergrenzen der HF-Zonen ohne die oberste: sechs Werte bei 7 Zonen, vier bei 5 Zonen. Intervals.icu
     * liefert als letzten Wert die maximale Herzfrequenz; er ist keine Zonengrenze und entfällt. Erkennbar
     * falsche oder unbekannte Schemata werden durch die Friel-Prozentsätze der LTHR ersetzt.
     */
    private fun hrBounds(athlete: AthleteProfile): List<Int> {
        val lthr = athlete.lthr
        val fallback = AthleteProfile.DEFAULT_HR_ZONES_PCT_LTHR.map { (lthr * it / 100.0).roundToInt() }
        var own = athlete.hrZoneUpperBpm.filter { it in 1..998 }
        if (own.isNotEmpty() && own.last() >= athlete.maxHr - 1) own = own.dropLast(1)
        if (own.size != 6 && own.size != 4) return fallback
        if (!own.zipWithNext().all { (a, b) -> a < b }) return fallback
        // Die Obergrenze der Schwellenzone (Z4) muss in der Nähe der LTHR liegen, sonst ist es ein anderes Schema
        val z4 = own[3].toDouble()
        val plausible = if (own.size == 6) z4 in lthr * 0.93..lthr * 1.03 else z4 in lthr * 0.98..lthr * 1.10
        return if (plausible) own else fallback
    }
}
