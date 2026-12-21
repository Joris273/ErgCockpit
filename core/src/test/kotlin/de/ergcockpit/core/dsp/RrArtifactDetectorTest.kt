package de.ergcockpit.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class RrArtifactDetectorTest {

    private fun clean(n: Int, seed: Long, mean: Double = 400.0, sd: Double = 4.0): MutableList<Double> {
        val r = Random(seed)
        return MutableList(n) { mean + sd * r.nextGaussian() }
    }

    @Test
    fun `saubere Reihe bleibt unmarkiert`() {
        val detector = RrArtifactDetector()
        assertTrue(clean(2000, 1).all { detector.classify(it) == ArtifactType.NONE })
    }

    @Test
    fun `Schwelle haengt von der Herzfrequenz ab`() {
        val detector = RrArtifactDetector()
        assertEquals(0.25, detector.thresholdFor(1000.0), 1e-9) // 60 bpm
        assertEquals(0.05, detector.thresholdFor(500.0), 1e-9) // 120 bpm
        assertEquals(0.15, detector.thresholdFor(60_000.0 / 87.5), 1e-9)
    }

    @Test
    fun `ausgelassener Schlag und Zusatzschlag werden genau markiert`() {
        val series = clean(300, 2)
        series[100] = 800.0 // ausgelassener Schlag: doppeltes Intervall
        series[200] = 210.0 // Zusatzschlag: zwei kurze Intervalle
        series[201] = 190.0
        val detector = RrArtifactDetector()
        val marks = series.map { detector.classify(it) }
        assertEquals(ArtifactType.TOO_LONG, marks[100])
        assertEquals(ArtifactType.OUT_OF_RANGE, marks[200])
        assertEquals(ArtifactType.OUT_OF_RANGE, marks[201])
        assertEquals(3, marks.count { it != ArtifactType.NONE })
    }

    @Test
    fun `Extrasystole mit kompensatorischer Pause markiert beide Intervalle`() {
        val series = clean(200, 3, mean = 500.0)
        series[80] = 330.0
        series[81] = 670.0
        val detector = RrArtifactDetector()
        val marks = series.map { detector.classify(it) }
        assertEquals(ArtifactType.TOO_SHORT, marks[80])
        assertEquals(ArtifactType.TOO_LONG, marks[81])
        assertEquals(2, marks.count { it != ArtifactType.NONE })
    }

    @Test
    fun `schnelle echte HF-Aenderung wird nicht markiert`() {
        val detector = RrArtifactDetector()
        var rr = 600.0
        val series = ArrayList<Double>()
        repeat(20) { series.add(rr) }
        // Antritt: 3 % kürzer je Schlag, danach Erholung 2,5 % länger je Schlag
        repeat(18) { rr *= 0.97; series.add(rr) }
        repeat(20) { rr *= 1.025; series.add(rr) }
        val marks = series.map { detector.classify(it) }
        assertTrue("markiert: ${marks.count { it != ArtifactType.NONE }}", marks.all { it == ArtifactType.NONE })
    }

    @Test
    fun `anhaltender neuer Pegel wird nach wenigen Schlaegen uebernommen`() {
        val detector = RrArtifactDetector(rebaselineAfter = 5)
        repeat(50) { detector.classify(400.0) }
        val marks = (1..20).map { detector.classify(520.0) }
        assertTrue(marks.take(4).all { it == ArtifactType.TOO_LONG })
        assertTrue(marks.drop(4).all { it == ArtifactType.NONE })
    }

    @Test
    fun `Werte ausserhalb des physiologischen Bereichs`() {
        val detector = RrArtifactDetector()
        repeat(10) { detector.classify(450.0) }
        assertEquals(ArtifactType.OUT_OF_RANGE, detector.classify(120.0))
        assertEquals(ArtifactType.OUT_OF_RANGE, detector.classify(3000.0))
        assertEquals(ArtifactType.OUT_OF_RANGE, detector.classify(Double.NaN))
        assertEquals(ArtifactType.NONE, detector.classify(452.0))
    }
}

class HrvAnalyzerTest {

    /** Speist eine R-R-Reihe sekundenweise ein, wie es der Sensor tut. */
    private fun feed(analyzer: HrvAnalyzer, rr: List<Double>, startMs: Long = 1_000_000L): Pair<Long, List<RrBeat>> {
        val beats = ArrayList<RrBeat>()
        var beatTime = startMs.toDouble()
        var packetEnd = startMs + 1000
        val packet = ArrayList<Double>()
        for (value in rr) {
            beatTime += value
            while (beatTime > packetEnd) {
                if (packet.isNotEmpty()) {
                    beats += analyzer.addPacket(packetEnd, packet.toList())
                    packet.clear()
                }
                packetEnd += 1000
            }
            packet.add(value)
        }
        if (packet.isNotEmpty()) beats += analyzer.addPacket(packetEnd, packet.toList())
        return packetEnd to beats
    }

    // Streuung wie bei realer Belastung: bei 143 bpm liegt die Schlag-zu-Schlag-Streuung bei wenigen ms.
    private fun white(n: Int, seed: Long, mean: Double = 420.0, sd: Double = 3.0): MutableList<Double> {
        val r = Random(seed)
        return MutableList(n) { mean + sd * r.nextGaussian() }
    }

    @Test
    fun `Fenster umfasst die letzten zwei Minuten`() {
        val analyzer = HrvAnalyzer()
        val (t1, _) = feed(analyzer, white(120, 1)) // rund 50 s
        val (t2, _) = feed(analyzer, white(250, 2), startMs = t1)
        val snapshot = analyzer.compute(t2)
        assertEquals(0.0, snapshot.artifactPct, 0.0)
        assertTrue(snapshot.beatCount in 270..300)
        assertEquals(420.0, snapshot.meanRrMs!!, 3.0)
    }

    @Test
    fun `injizierte Einzel-Artefakte ergeben die erwartete Artefaktrate`() {
        val series = white(400, 3)
        // Nur die letzten 120 s liegen im Fenster: sechs ausgelassene Schläge dort einbauen.
        val positions = listOf(150, 190, 230, 270, 310, 350)
        positions.forEach { series[it] = series[it] * 2.0 }
        val analyzer = HrvAnalyzer()
        val (now, beats) = feed(analyzer, series)
        val snapshot = analyzer.compute(now)

        assertEquals(6, snapshot.artifactCount)
        assertEquals(100.0 * 6 / snapshot.beatCount, snapshot.artifactPct, 1e-9)
        assertTrue(snapshot.artifactPct > 1.5 && snapshot.artifactPct < 3.0)

        // Rohwerte unverändert, Markierung getrennt
        positions.forEach { p ->
            assertEquals(series[p], beats[p].rrMs, 0.0)
            assertEquals(ArtifactType.TOO_LONG, beats[p].artifact)
        }
        assertEquals(6, beats.count { it.isArtifact })
        assertEquals(6, analyzer.totalArtifacts)
        assertEquals(400, analyzer.totalBeats)
    }

    @Test
    fun `hohe Artefaktrate unterdrueckt die Atemschaetzung`() {
        val series = white(400, 4)
        for (p in 130 until 400 step 12) series[p] = series[p] * 2.0
        val analyzer = HrvAnalyzer()
        val (now, _) = feed(analyzer, series)
        val snapshot = analyzer.compute(now)
        assertTrue("Artefaktrate ${snapshot.artifactPct}", snapshot.artifactPct > 5.0)
        assertNull("ohne verlässliche Reihe keine Atemfrequenz", snapshot.respirationRate)
    }

    @Test
    fun `Schlagzeiten laufen monoton und enden an der Paketzeit`() {
        val analyzer = HrvAnalyzer()
        val first = analyzer.addPacket(10_000L, listOf(400.0, 410.0))
        assertEquals(10_000L, first.last().timeMs)
        assertEquals(9_590L, first.first().timeMs)
        val second = analyzer.addPacket(11_000L, listOf(395.0, 405.0))
        assertEquals(10_395L, second.first().timeMs)
        // Verbindungslücke: neu aufsetzen statt die alte Zeit fortzuschreiben
        val later = analyzer.addPacket(30_000L, listOf(400.0))
        assertEquals(30_000L, later.single().timeMs)
    }

    @Test
    fun `H1 verspaetetes Paket und kurz darauf das naechste - Schlagzeiten laufen nie zurueck`() {
        val analyzer = HrvAnalyzer()
        val times = ArrayList<Long>()
        times += analyzer.addPacket(1_350L, listOf(500.0, 500.0)).map { it.timeMs }
        times += analyzer.addPacket(1_550L, listOf(510.0, 490.0)).map { it.timeMs }
        assertEquals("nicht fallend: $times", times.sorted(), times)
        assertEquals(1_550L, times.last())
        assertTrue(times.all { it <= 1_550L })
    }

    @Test
    fun `H1 defekter Hoechstwert 65535 - der Schlag davor springt nicht zurueck`() {
        val analyzer = HrvAnalyzer()
        val before = analyzer.addPacket(10_000L, listOf(800.0)).single().timeMs
        val beats = analyzer.addPacket(11_000L, listOf(800.0, 63_999.0234375))
        val times = listOf(before) + beats.map { it.timeMs }
        assertEquals("nicht fallend: $times", times.sorted(), times)
        assertEquals(11_000L, times.last())
    }
}
