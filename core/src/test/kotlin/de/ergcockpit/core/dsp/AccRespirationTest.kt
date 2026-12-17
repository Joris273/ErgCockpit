package de.ergcockpit.core.dsp

import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.engine.AccPacket
import de.ergcockpit.core.engine.EngineConfig
import de.ergcockpit.core.engine.RideEngine
import de.ergcockpit.core.protocol.AccFrame
import de.ergcockpit.core.protocol.PolarPmdCodec
import de.ergcockpit.core.sim.SimChest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Atemfrequenz aus der Brustkorbbewegung: Trennung vom Treten, Oberwellen, Ablehnung ohne Atmung. */
class AccRespirationTest {

    /**
     * 60 s Beschleunigung auf dem 10-Hz-Raster: Atmung (mit wählbarer Oberwelle) auf z und x, Treten
     * (Kurbel- und Pedalfrequenz) vor allem auf x, Rauschen auf allen Achsen.
     */
    private fun signal(
        breathsPerMin: Double?,
        breathMg: Double,
        harmonic: Double = 0.0,
        cadenceRpm: Double,
        swayMg: Double,
        seed: Int = 1,
    ): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val r = Random(seed)
        val n = 600
        val fb = (breathsPerMin ?: 0.0) / 60.0
        val fc = cadenceRpm / 60.0
        val x = DoubleArray(n)
        val y = DoubleArray(n)
        val z = DoubleArray(n)
        for (k in 0 until n) {
            val t = k / AccRespirationEstimator.GRID_HZ
            val breath = if (breathsPerMin == null) 0.0 else breathMg * (sin(2 * PI * fb * t) + harmonic * sin(4 * PI * fb * t + 0.7))
            val sway = swayMg * sin(2 * PI * fc * t) + 0.5 * swayMg * sin(4 * PI * fc * t + 1.0)
            x[k] = 50 + 0.4 * breath + sway + r.nextDouble(-5.0, 5.0)
            y[k] = -980 + 0.2 * breath + 0.3 * sway + r.nextDouble(-5.0, 5.0)
            z[k] = 130 + breath + 0.2 * sway + r.nextDouble(-5.0, 5.0)
        }
        return Triple(x, y, z)
    }

    @Test
    fun `Atmung wird trotz kraeftigem Treten gefunden`() {
        val (x, y, z) = signal(18.0, breathMg = 10.0, cadenceRpm = 90.0, swayMg = 40.0)
        val est = AccRespirationEstimator.estimate(x, y, z, cadenceRpm = 90.0)
        assertNotNull(est)
        assertEquals(18.0, est!!, 0.6)
    }

    @Test
    fun `starke Oberwelle eines flachen Atemzugs zaehlt nicht doppelt`() {
        // Oberwelle fast so stark wie der Grundton: genau der Fall, in dem eine Spektralspitze bei 32/min läge
        val (x, y, z) = signal(16.0, breathMg = 8.0, harmonic = 1.1, cadenceRpm = 88.0, swayMg = 30.0)
        val est = AccRespirationEstimator.estimate(x, y, z, cadenceRpm = 88.0)
        assertNotNull(est)
        assertEquals(16.0, est!!, 0.6)
    }

    @Test
    fun `niedrige Trittfrequenz wird ueber eine Kurbelumdrehung ausgeblendet`() {
        // K3 mit 64 rpm: Kurbelfrequenz 1,07 Hz liegt nah am Atemband und schwingt kräftig
        val (x, y, z) = signal(22.0, breathMg = 6.0, cadenceRpm = 64.0, swayMg = 80.0)
        val est = AccRespirationEstimator.estimate(x, y, z, cadenceRpm = 64.0)
        assertNotNull(est)
        assertEquals(22.0, est!!, 0.6)
    }

    @Test
    fun `Trittfrequenz weicht einige rpm von der Trainermeldung ab`() {
        // Die Kadenz kommt vom Trainer und schwankt; das Filter muss auch neben der Kerbe genug dämpfen
        val (x, y, z) = signal(20.0, breathMg = 8.0, cadenceRpm = 93.0, swayMg = 40.0, seed = 7)
        val est = AccRespirationEstimator.estimate(x, y, z, cadenceRpm = 88.0)
        assertNotNull(est)
        assertEquals(20.0, est!!, 0.6)
        val (nx, ny, nz) = signal(null, breathMg = 0.0, cadenceRpm = 93.0, swayMg = 40.0, seed = 7)
        assertNull(AccRespirationEstimator.estimate(nx, ny, nz, cadenceRpm = 88.0))
    }

    @Test
    fun `ohne Atembewegung gibt es keinen Wert`() {
        val (x, y, z) = signal(null, breathMg = 0.0, cadenceRpm = 90.0, swayMg = 40.0)
        assertNull(AccRespirationEstimator.estimate(x, y, z, cadenceRpm = 90.0))
    }

    @Test
    fun `Lagesprung beim Umsetzen verfaelscht die Atemfrequenz nicht`() {
        // Wie am echten Gurt gemessen: ruhiges Sitzen, 14 Atemzüge/min mit etwa 15 mG, dann lehnt sich der Fahrer
        // zur Seite (Sprung um 150–200 mG, zehnmal größer als die Atmung) und bleibt so sitzen.
        val (x, y, z) = signal(14.0, breathMg = 15.0, harmonic = 0.4, cadenceRpm = 0.0, swayMg = 0.0, seed = 5)
        for (k in 280 until 600) {
            val ramp = ((k - 280) / 12.0).coerceAtMost(1.0)
            y[k] += 180.0 * ramp
            z[k] -= 150.0 * ramp
            x[k] -= 60.0 * ramp
        }
        val est = AccRespirationEstimator.estimate(x, y, z, cadenceRpm = null)
        assertNotNull(est)
        assertEquals(14.0, est!!, 0.6)
    }

    @Test
    fun `abwechselnd tiefe und flache Atemzuege ergeben nicht die halbe Frequenz`() {
        // Jeder zweite Atemzug tiefer: der Verlauf wiederholt sich nach zwei Atemzügen am stärksten
        val r = Random(11)
        val fb = 16.0 / 60.0
        val x = DoubleArray(600)
        val y = DoubleArray(600)
        val z = DoubleArray(600)
        for (k in 0 until 600) {
            val t = k / AccRespirationEstimator.GRID_HZ
            val depth = 1.0 + 0.6 * sin(PI * fb * t)
            val breath = 12.0 * depth * sin(2 * PI * fb * t)
            x[k] = 0.4 * breath + r.nextDouble(-5.0, 5.0)
            y[k] = -980 + 0.2 * breath + r.nextDouble(-5.0, 5.0)
            z[k] = 130 + breath + r.nextDouble(-5.0, 5.0)
        }
        val est = AccRespirationEstimator.estimate(x, y, z, cadenceRpm = null)
        assertNotNull(est)
        assertEquals(16.0, est!!, 0.6)
    }

    @Test
    fun `langsames Wandern des Oberkoerpers ohne Atmung ergibt keinen Wert`() {
        for (seed in 1..5) {
            val r = Random(seed)
            val axes = Array(3) { DoubleArray(600) }
            val drift = DoubleArray(3)
            for (k in 0 until 600) {
                for (a in 0 until 3) {
                    drift[a] += r.nextDouble(-2.5, 2.5)
                    axes[a][k] = drift[a] + r.nextDouble(-5.0, 5.0)
                }
            }
            assertNull("Seed $seed", AccRespirationEstimator.estimate(axes[0], axes[1], axes[2], cadenceRpm = null))
        }
    }

    @Test
    fun `Puffer mit 50-Hz-Paketen aus dem Brustkorbmodell`() {
        val chest = SimChest(seed = 3)
        val acc = AccRespiration()
        var now = 1_797_000_000_000L
        repeat(70) {
            now += 1000
            val (x, y, z) = chest.step(heartRate = 130, cadenceRpm = 90.0)
            acc.add(now, 50, x, y, z)
        }
        val est = acc.estimate(now, cadenceRpm = 90.0)
        assertNotNull(est)
        assertEquals(chest.breathsPerMin, est!!, 0.8)
        // nach einer Funkpause von mehr als 3 s gilt der Wert nicht mehr
        assertNull(acc.estimate(now + 4000, cadenceRpm = 90.0))
    }

    @Test
    fun `Engine nimmt die Atemfrequenz aus der Bewegung, sobald Beschleunigung kommt`() {
        val workout = Workout("w", "Test", steps = listOf(WorkoutStep("Konstant", 600, PowerSpec.Watts(150.0))), source = WorkoutSource.FILE_ZWO)
        val engine = RideEngine(workout, EngineConfig(athlete = AthleteProfile(ftpW = 250, lthr = 165, maxHr = 185), softStartSeconds = 0))
        val chest = SimChest(seed = 4)
        var now = 1_797_000_000_000L
        engine.start()
        repeat(80) {
            now += 1000
            val (x, y, z) = chest.step(heartRate = 110, cadenceRpm = 85.0)
            engine.onAcc(AccPacket(now, AccFrame(now * 1_000_000L, x, y, z), 50))
            engine.tick(now)
        }
        val state = engine.currentState()
        assertTrue(state.respirationFromMotion)
        assertEquals(chest.breathsPerMin, state.respirationRate!!, 0.8)
        // Gurt ohne Beschleunigung: zurück auf die Schätzung aus den R-R-Intervallen (hier ohne Schläge: kein Wert)
        repeat(10) {
            now += 1000
            engine.tick(now)
        }
        assertTrue(!engine.currentState().respirationFromMotion)
    }

    @Test
    fun `PMD-Beschleunigung - Startkommando und 16-Bit-Frame`() {
        assertArrayEquals(
            byteArrayOf(0x02, 0x02, 0x00, 0x01, 0x32, 0x00, 0x01, 0x01, 0x10, 0x00, 0x02, 0x01, 0x04, 0x00),
            PolarPmdCodec.startAcc(),
        )
        assertArrayEquals(byteArrayOf(0x03, 0x02), PolarPmdCodec.stopAcc())
        // Messart 2, Zeitstempel 8 Byte, Frame-Typ 1 (16 Bit), zwei Samples: (−5, 1000, −990) und (12, −1, 7)
        val bytes = byteArrayOf(
            0x02, 1, 2, 3, 4, 5, 6, 7, 8, 0x01,
            0xFB.toByte(), 0xFF.toByte(), 0xE8.toByte(), 0x03, 0x22, 0xFC.toByte(),
            0x0C, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x07, 0x00,
        )
        val frame = PolarPmdCodec.parseAccFrame(bytes)!!
        assertArrayEquals(intArrayOf(-5, 12), frame.xMg)
        assertArrayEquals(intArrayOf(1000, -1), frame.yMg)
        assertArrayEquals(intArrayOf(-990, 7), frame.zMg)
        assertEquals(PolarPmdCodec.TYPE_ACC, PolarPmdCodec.measurementType(bytes))
        // EKG-Paket ist kein Beschleunigungs-Frame, komprimierte Frames werden nicht geraten
        assertNull(PolarPmdCodec.parseAccFrame(byteArrayOf(0x00, 1, 2, 3, 4, 5, 6, 7, 8, 0x00, 1, 2, 3)))
        assertNull(PolarPmdCodec.parseAccFrame(byteArrayOf(0x02, 1, 2, 3, 4, 5, 6, 7, 8, 0x81.toByte(), 1, 2, 3, 4, 5, 6)))
    }
}
