package de.ergcockpit.core.sim

import de.ergcockpit.core.dsp.ArtifactType
import de.ergcockpit.core.dsp.robust.RobustDfa
import de.ergcockpit.core.dsp.RrArtifactDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimulatorTest {

    @Test
    fun `Trainer erreicht eine neue Vorgabe nach etwa drei bis fuenf Sekunden`() {
        val trainer = SimTrainer(seed = 1)
        trainer.targetW = 100.0
        repeat(30) { trainer.step() }
        trainer.targetW = 200.0
        val response = (1..8).map { trainer.step().powerW }
        assertTrue("nach 1 s noch nahe am alten Wert (${response[0]})", response[0] < 125)
        assertTrue("nach 2 s erst unterwegs (${response[1]})", response[1] < 180)
        assertTrue("nach 5 s praktisch angekommen (${response[4]})", response[4] in 188..212)
        val settled = (1..60).map { trainer.step().powerW }
        assertEquals(200.0, settled.average(), 2.0)
        assertTrue("Rauschen bleibt klein", settled.all { it in 190..210 })
    }

    @Test
    fun `Tretpause und freie Fahrt`() {
        val trainer = SimTrainer(seed = 2)
        trainer.targetW = 180.0
        repeat(20) { trainer.step() }
        trainer.pedaling = false
        val coasting = (1..8).map { trainer.step() }
        assertEquals(0, coasting.last().powerW)
        assertEquals(0.0, coasting.last().cadenceRpm, 0.0)
        trainer.pedaling = true
        trainer.targetW = null
        repeat(15) { trainer.step() }
        assertEquals(130.0, trainer.step().powerW.toDouble(), 8.0)
    }

    @Test
    fun `freie Fahrt gegen eine Steigung - Leistung aus Gang, Tritt und Steigung, am Berg tritt der Fahrer an`() {
        fun ride(gear: SimGear, gradePct: Double, seconds: Int): SimTrainerOutput {
            val trainer = SimTrainer(seed = 5)
            trainer.targetW = 125.0
            repeat(20) { trainer.step() }
            trainer.gear = gear
            trainer.climb(gradePct)
            return (1..seconds).map { trainer.step() }.takeLast(10).let { last ->
                SimTrainerOutput(last.map { it.powerW }.average().toInt(), last.map { it.cadenceRpm }.average(), 0.0)
            }
        }
        val level = ride(SimGear(42, 16), 0.0, 25)
        assertEquals("rollt in der Ebene mit", 88.0, level.cadenceRpm, 3.0)
        assertEquals(133.0, level.powerW.toDouble(), 15.0)
        assertTrue("schwerer Gang, mehr Leistung", ride(SimGear(42, 14), 0.0, 25).powerW > level.powerW + 30)
        val climb = ride(SimGear(42, 16), 4.0, 25)
        assertEquals(98.0, climb.cadenceRpm, 3.0)
        assertEquals(446.0, climb.powerW.toDouble(), 35.0)
        assertEquals("auch ohne Berg geht es nach dem Vorlauf los", 98.0, ride(SimGear(42, 12), 0.0, 60).cadenceRpm, 3.0)
    }

    @Test
    fun `Herzfrequenz steigt verzoegert und die R-R-Reihe passt dazu`() {
        val heart = SimHeart(seed = 3, ftpW = 250.0)
        repeat(120) { heart.step(100.0) }
        val low = heart.hr
        val rise = (1..300).map { heart.step(200.0); heart.hr }
        assertTrue("nach 10 s erst ein kleiner Teil des Anstiegs", rise[9] - low < 0.4 * (rise.last() - low))
        assertTrue("nach 5 min weitgehend eingeschwungen", rise.last() - rise[240] < 2.0)
        assertTrue("HF bei 200 W plausibel (${rise.last()})", rise.last() in 135.0..160.0)

        val rr = ArrayList<Double>()
        var seconds = 0
        repeat(120) {
            heart.step(200.0).measurement?.let { rr += it.rrMs }
            seconds++
        }
        assertEquals("Summe der Intervalle entspricht der Zeit", seconds * 1000.0, rr.sum(), 1500.0)
        assertEquals(60_000.0 / heart.hr, rr.average(), 12.0)
    }

    @Test
    fun `DFA a1 der erzeugten Reihe sinkt mit der Belastung`() {
        fun alphaAt(power: Double, seed: Long): Double {
            val heart = SimHeart(seed = seed, ftpW = 250.0)
            repeat(400) { heart.step(power) }
            val rr = ArrayList<Double>()
            repeat(240) { heart.step(power).measurement?.let { rr += it.rrMs } }
            return RobustDfa.dfaAlpha1(rr.toDoubleArray(), null).alpha1
        }
        val easy = (1L..5L).map { alphaAt(125.0, it) }.average() // 50 % FTP
        val vt1 = (1L..5L).map { alphaAt(195.0, it) }.average() // 78 % FTP
        val threshold = (1L..5L).map { alphaAt(250.0, it) }.average() // 100 % FTP
        assertTrue("locker $easy", easy > 0.85)
        assertEquals("an der ersten Schwelle", 0.75, vt1, 0.15)
        assertTrue("an der FTP $threshold", threshold < 0.68)
        assertTrue(easy > vt1 && vt1 > threshold)
    }

    @Test
    fun `Atemfrequenz der erzeugten Reihe wird richtig oder gar nicht erkannt`() {
        var found = 0
        for (pct in listOf(0.45, 0.6, 0.7, 0.8, 0.95)) for (seed in 1L..4L) {
            val heart = SimHeart(seed = seed, ftpW = 250.0)
            repeat(400) { heart.step(250.0 * pct) }
            val times = ArrayList<Double>()
            val rr = ArrayList<Double>()
            var t = 0.0
            repeat(60) {
                heart.step(250.0 * pct).measurement?.rrMs?.forEach {
                    t += it / 1000.0
                    times += t
                    rr += it
                }
            }
            val expected = (0.2 + 0.32 * pct) * 60.0
            val estimate = de.ergcockpit.core.dsp.RespirationEstimator.estimate(times.toDoubleArray(), rr.toDoubleArray())
            if (estimate != null) {
                found++
                assertEquals("bei ${(pct * 100).toInt()} % FTP, Startwert $seed", expected, estimate, 2.5)
            }
        }
        assertTrue("in der Mehrzahl der Fälle erkannt ($found von 20)", found >= 12)
    }

    @Test
    fun `eingespeiste Stoerungen erscheinen wie beim echten Gurt`() {
        val heart = SimHeart(seed = 4, ftpW = 250.0)
        val detector = RrArtifactDetector()
        repeat(200) { heart.step(180.0).measurement!!.rrMs.forEach { detector.classify(it) } }

        heart.inject(SimArtifact.MISSED_BEAT)
        val marks = ArrayList<ArtifactType>()
        repeat(5) { heart.step(180.0).measurement!!.rrMs.forEach { marks += detector.classify(it) } }
        assertEquals("genau ein überlanges Intervall", listOf(ArtifactType.TOO_LONG), marks.filter { it != ArtifactType.NONE })

        val before = heart.step(180.0).measurement!!.bpm
        heart.inject(SimArtifact.SPIKE)
        val spike = (1..3).map { heart.step(180.0).measurement!! }
        assertTrue(spike.all { it.bpm > before + 35 })
        assertTrue(spike.all { m -> m.rrMs.all { it < 300.0 } })
        assertEquals(before.toDouble(), heart.step(180.0).measurement!!.bpm.toDouble(), 6.0)

        heart.inject(SimArtifact.DROPOUT)
        val dropout = (1..6).map { heart.step(180.0) }
        assertTrue(dropout.all { it.measurement == null && it.ecgUv.isEmpty() })
        assertNotNull(heart.step(180.0).measurement)
    }

    @Test
    fun `EKG mit 130 Hz und deutlichen R-Zacken`() {
        val heart = SimHeart(seed = 5)
        repeat(30) { heart.step(150.0) }
        val ecg = (1..10).flatMap { heart.step(150.0).ecgUv.toList() }
        assertEquals(1300, ecg.size)
        assertTrue("R-Zacken um 1 mV", ecg.max() in 800..1500)
        val peaks = de.ergcockpit.core.ecg.RPeakDetector.detect(ecg.toIntArray())
        val expectedBeats = heart.hr / 60.0 * 10.0
        assertEquals(expectedBeats, peaks.size.toDouble(), 2.0)
    }

    @Test
    fun `gleicher Startwert ergibt dieselbe Fahrt`() {
        fun run(): List<Int?> {
            val trainer = SimTrainer(seed = 9)
            val heart = SimHeart(seed = 10)
            trainer.targetW = 160.0
            return (1..300).map { heart.step(trainer.step().powerW.toDouble()).measurement?.bpm }
        }
        assertEquals(run(), run())
        assertNull(null)
    }
}
