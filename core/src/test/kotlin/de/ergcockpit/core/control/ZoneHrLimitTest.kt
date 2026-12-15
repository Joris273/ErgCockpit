package de.ergcockpit.core.control

import de.ergcockpit.core.domain.AthleteProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoneHrLimitTest {

    /**
     * Profil wie von Intervals.icu geliefert: sieben Leistungszonen (letzte offen = 999), sieben HF-Zonen
     * (sechs Grenzen und als letzter Wert die maximale HF), Sweet-Spot-Band 84–97 % FTP getrennt davon.
     */
    private val friel = AthleteProfile(
        ftpW = 250, lthr = 165, maxHr = 185,
        powerZoneUpperPct = listOf(55, 75, 90, 105, 120, 150, 999),
        hrZoneUpperBpm = listOf(132, 147, 153, 163, 168, 173, 185),
        sweetSpotMinPct = 84, sweetSpotMaxPct = 97,
    )

    private fun limit(athlete: AthleteProfile, pctFtp: Double) = ZoneHrLimit.forTarget(athlete, athlete.ftpW * pctFtp / 100.0)

    @Test
    fun `sieben HF-Zonen - Erholung, Grundlage und Tempo erhalten die Obergrenze ihrer HF-Zone`() {
        assertEquals(ZoneLimit(1, false, 1, 132, 137.5), limit(friel, 50.0))
        assertEquals(ZoneLimit(2, false, 2, 147, 187.5), limit(friel, 70.0))
        // Tempo unterhalb des Sweet-Spots: angehoben wird höchstens bis zum Beginn des Sweet-Spots
        assertEquals(ZoneLimit(3, false, 3, 153, 210.0), limit(friel, 80.0))
        assertEquals(ZoneLimit(3, false, 3, 153, 210.0), limit(friel, 83.6))
    }

    @Test
    fun `Sweet-Spot gehoert zur HF-Zone unter der Schwelle - quer ueber Tempo und Schwellenzone`() {
        // obere Tempozone
        assertEquals(ZoneLimit(3, true, 4, 163, 242.5), limit(friel, 84.0))
        assertEquals(ZoneLimit(3, true, 4, 163, 242.5), limit(friel, 90.0))
        // untere Schwellenzone
        assertEquals(ZoneLimit(4, true, 4, 163, 242.5), limit(friel, 94.0))
        assertEquals(ZoneLimit(4, true, 4, 163, 242.5), limit(friel, 97.0))
        // zwischen Sweet-Spot und Schwelle: gleiche HF-Zone, angehoben wird bis zur FTP
        assertEquals(ZoneLimit(4, false, 4, 163, 250.0), limit(friel, 98.4))
    }

    @Test
    fun `ohne brauchbares Sweet-Spot-Band gelten die reinen Leistungszonen`() {
        val none = friel.copy(sweetSpotMinPct = 0, sweetSpotMaxPct = 0)
        assertEquals(ZoneLimit(3, false, 3, 153, 225.0), limit(none, 85.0))
        assertEquals(ZoneLimit(3, false, 3, 153, 225.0), limit(none, 90.0))
        assertEquals(ZoneLimit(4, false, 4, 163, 250.0), limit(none, 95.0))
        // Band, das nicht in der Tempozone beginnt, wird ignoriert
        assertEquals(ZoneLimit(2, false, 2, 147, 187.5), limit(friel.copy(sweetSpotMinPct = 60), 70.0))
        assertEquals(ZoneLimit(3, false, 3, 153, 225.0), limit(friel.copy(sweetSpotMinPct = 60), 85.0))
        // Band, das über die Schwelle reicht, endet an der Schwelle
        val wide = friel.copy(sweetSpotMaxPct = 103)
        assertTrue(limit(wide, 99.0).sweetSpot)
        assertEquals(4, limit(wide, 99.0).hrZone)
        assertFalse(limit(wide, 100.0).sweetSpot)
        assertEquals(5, limit(wide, 100.0).hrZone)
    }

    @Test
    fun `Schwellenzone teilt sich an der FTP in SubThreshold und SuperThreshold`() {
        assertEquals(ZoneLimit(4, false, 4, 163, 250.0), limit(friel, 99.6))
        // an und über der Schwelle: HF bis 102 % LTHR
        assertEquals(ZoneLimit(4, false, 5, 168, 262.5), limit(friel, 100.0))
        assertEquals(ZoneLimit(4, false, 5, 168, 262.5), limit(friel, 105.0))
    }

    @Test
    fun `VO2max gehoert zur Zone Aerobic Capacity, darueber gibt es keine Grenze`() {
        assertEquals(ZoneLimit(5, false, 6, 173, 300.0), limit(friel, 110.0))
        assertEquals(ZoneLimit(5, false, 6, 173, 300.0), limit(friel, 120.0))
        assertEquals(ZoneLimit(6, false, null, null, null), limit(friel, 130.0))
        assertEquals(ZoneLimit(7, false, null, null, null), limit(friel, 200.0))
    }

    @Test
    fun `Zonengrenzen gehoeren zur unteren Zone`() {
        assertEquals(1, limit(friel, 55.0).powerZone)
        assertEquals(2, limit(friel, 55.4).powerZone)
        assertEquals(2, limit(friel, 75.0).powerZone)
        assertEquals(3, limit(friel, 90.0).powerZone)
        assertEquals(4, limit(friel, 90.4).powerZone)
        assertEquals(4, limit(friel, 105.0).powerZone)
        assertEquals(5, limit(friel, 105.4).powerZone)
    }

    @Test
    fun `die Grenze steigt mit der Leistung nie ab`() {
        var last = 0
        var pct = 30.0
        while (pct <= 120.0) {
            val bpm = limit(friel, pct).limitBpm ?: error("ohne Grenze bei $pct %")
            assertTrue("Grenze fällt bei $pct %: $bpm < $last", bpm >= last)
            last = bpm
            pct += 0.5
        }
    }

    @Test
    fun `fuenf HF-Zonen nach Coggan - unter der Schwelle gilt die LTHR, VO2max bleibt ohne Grenze`() {
        val coggan = friel.copy(hrZoneUpperBpm = listOf(112, 137, 155, 173, 185))
        assertEquals(ZoneLimit(1, false, 1, 112, 137.5), limit(coggan, 50.0))
        assertEquals(ZoneLimit(2, false, 2, 137, 187.5), limit(coggan, 70.0))
        assertEquals(ZoneLimit(3, false, 3, 155, 210.0), limit(coggan, 80.0))
        assertEquals(ZoneLimit(3, true, 4, 165, 242.5), limit(coggan, 90.0))
        assertEquals(ZoneLimit(4, false, 4, 165, 250.0), limit(coggan, 99.0))
        assertEquals(ZoneLimit(4, false, 4, 173, 262.5), limit(coggan, 102.0))
        assertEquals(ZoneLimit(5, false, null, null, 300.0), limit(coggan, 110.0))
    }

    @Test
    fun `ohne Zonen im Profil gelten die Friel-Prozentsaetze der LTHR`() {
        val plain = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185)
        assertEquals(134, limit(plain, 50.0).limitBpm) // 81 %
        assertEquals(147, limit(plain, 70.0).limitBpm) // 89 %
        assertEquals(153, limit(plain, 80.0).limitBpm) // 93 %
        assertEquals(163, limit(plain, 90.0).limitBpm) // Sweet-Spot: 99 %
        assertEquals(163, limit(plain, 95.0).limitBpm) // 99 %
        assertEquals(168, limit(plain, 100.0).limitBpm) // 102 %
        assertEquals(173, limit(plain, 110.0).limitBpm) // 105 %
    }

    @Test
    fun `sechs Grenzen ohne Maximalwert sind ebenfalls sieben Zonen`() {
        val open = friel.copy(hrZoneUpperBpm = listOf(132, 147, 153, 163, 168, 173))
        assertEquals(listOf(132, 147, 153, 163, 168, 173), listOf(50.0, 70.0, 80.0, 95.0, 100.0, 110.0).map { limit(open, it).limitBpm })
    }

    @Test
    fun `unbekanntes oder unplausibles Zonenschema faellt auf die LTHR-Tabelle zurueck`() {
        // drei Zonen
        assertEquals(147, limit(friel.copy(hrZoneUpperBpm = listOf(140, 160, 185)), 70.0).limitBpm)
        // sieben Zonen, deren Schwellenzone weit unter der LTHR endet (LTHR passt nicht zu den Zonen)
        assertEquals(147, limit(friel.copy(hrZoneUpperBpm = listOf(100, 110, 120, 130, 140, 150, 185)), 70.0).limitBpm)
        // nicht aufsteigend
        assertEquals(147, limit(friel.copy(hrZoneUpperBpm = listOf(132, 153, 147, 163, 168, 173, 185)), 70.0).limitBpm)
    }

    @Test
    fun `abweichende Anzahl von Leistungszonen nutzt die Coggan-Grenzen`() {
        val fiveZones = friel.copy(powerZoneUpperPct = listOf(60, 80, 95, 110))
        assertEquals(ZoneLimit(2, false, 2, 147, 187.5), limit(fiveZones, 70.0))
        // eigene Grenzen bei sieben Zonen werden übernommen
        val custom = friel.copy(powerZoneUpperPct = listOf(60, 76, 90, 105, 120, 150, 999))
        assertEquals(ZoneLimit(1, false, 1, 132, 150.0), limit(custom, 58.0))
    }

    @Test
    fun `ohne FTP gibt es keine Grenze`() {
        assertNull(ZoneHrLimit.forTarget(friel.copy(ftpW = 0), 200.0).limitBpm)
        assertNull(ZoneHrLimit.forTarget(friel, Double.NaN).limitBpm)
    }
}
