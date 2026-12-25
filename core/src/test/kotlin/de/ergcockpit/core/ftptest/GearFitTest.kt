package de.ergcockpit.core.ftptest

import de.ergcockpit.core.domain.FreeLoad
import de.ergcockpit.core.physics.PhysicsParams
import de.ergcockpit.core.sim.SimGear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Der Vorlauf misst den Gang und stellt die Startsteigung des All-outs darauf ein. */
class GearFitTest {

    private val physics = PhysicsParams()
    private val sprint = FreeLoad(gradePct = 3.0, expectedW = 500, cadenceRpm = 100)
    private val trial = FreeLoad(gradePct = 0.5, expectedW = 275, cadenceRpm = 95)

    private fun gear(sprocket: Int) = SimGear(42, sprocket)

    /** Rollt [seconds] Sekunden in der Ebene. */
    private fun GearFit.roll(gear: SimGear, seconds: Int, rpm: Double = 90.0) = apply {
        repeat(seconds) { add(physics.climbPowerW(gear.developmentM * rpm / 60, 0.0).roundToInt(), rpm) }
    }

    private fun fit(goal: FreeLoad = sprint) = GearFit(goal, physics)

    @Test
    fun `in jedem passenden Gang liegt bei Zieltrittfrequenz die erwartete Leistung an`() {
        for (goal in listOf(sprint, trial)) for (sprocket in listOf(11, 12, 14, 16, 18, 21, 24)) for (rpm in listOf(60.0, 90.0, 105.0)) {
            val lead = fit(goal).roll(gear(sprocket), 8, rpm).leadIn()
            val name = "${gear(sprocket)} bei $rpm rpm, ${goal.expectedW} W"
            assertEquals(name, GearStatus.FITS, lead.status)
            assertEquals(name, gear(sprocket).developmentM, lead.developmentM!!, 0.03)
            // 42×24 stößt für die Minute knapp an die 8 %
            val atGoal = physics.climbPowerW(gear(sprocket).developmentM * goal.cadenceRpm!! / 60, lead.startGradePct)
            assertEquals("$name: ${lead.startGradePct} %", goal.expectedW.toDouble(), atGoal, 0.07 * goal.expectedW)
            assertEquals("die Anzeige sagt dasselbe voraus", atGoal, lead.expectedW!!.toDouble(), 0.01 * goal.expectedW)
        }
    }

    @Test
    fun `schwere Gaenge brauchen wenig, leichte viel Steigung`() {
        val grades = listOf(11, 14, 16, 21).map { fit().roll(gear(it), 8).startGradePct }
        assertEquals(listOf(-0.2, 2.7, 4.1, 7.0), grades)
    }

    @Test
    fun `passt kein Gefaelle und keine Steigung mehr, muss geschaltet werden`() {
        val light = fit().roll(gear(28), 8).leadIn()
        assertEquals(GearStatus.TOO_LIGHT, light.status)
        assertEquals("die Steigung bleibt an der Grenze", 8.0, light.startGradePct, 0.0)
        assertTrue("${light.expectedW} W", light.expectedW!! < 450)
        val heavy = fit(trial).roll(gear(10), 8).leadIn()
        assertEquals(GearStatus.TOO_HEAVY, heavy.status)
        assertEquals(-2.0, heavy.startGradePct, 0.0)
        assertTrue("${heavy.expectedW} W", heavy.expectedW!! > 303)
    }

    @Test
    fun `gemessen wird erst nach dem Einschwingen und nach drei Sekunden`() {
        val fit = fit().roll(gear(16), 5)
        assertNull(fit.developmentM)
        assertEquals(GearStatus.MEASURING, fit.leadIn().status)
        assertNull(fit.leadIn().expectedW)
        assertEquals("bis dahin gilt die Startsteigung des Plans", 3.0, fit.startGradePct, 0.0)
        fit.roll(gear(16), 1)
        assertEquals(5.51, fit.developmentM!!, 0.03)
    }

    @Test
    fun `nach dem Schalten steht der neue Gang nach spaetestens fuenf Sekunden fest`() {
        for ((from, to) in listOf(16 to 14, 16 to 18, 21 to 12, 12 to 24)) {
            val fit = fit().roll(gear(from), 12).roll(gear(to), 5)
            assertEquals("$from → $to", gear(to).developmentM, fit.developmentM!!, 0.03)
        }
        // große Sprünge schon nach drei Sekunden: Die alten Werte passen erkennbar nicht mehr dazu
        assertEquals(gear(24).developmentM, fit().roll(gear(12), 12).roll(gear(24), 3).developmentM!!, 0.03)
    }

    @Test
    fun `wer nicht tritt, beschleunigt oder keine Werte liefert, wird nicht gemessen`() {
        val coasting = fit().apply { repeat(20) { add(0, 0.0) } }
        assertNull(coasting.developmentM)
        val noCadence = fit().apply { repeat(20) { add(150, null) } }
        assertNull(noCadence.developmentM)
        val speedingUp = fit().apply { repeat(20) { add(150 + 10 * it, 60.0 + 3 * it) } }
        assertNull(speedingUp.developmentM)
        assertEquals("dann gilt die Startsteigung des Plans", 3.0, speedingUp.startGradePct, 0.0)

        val gap = fit().roll(gear(16), 10).apply { repeat(5) { add(null, null) } }
        assertNotNull("ein Funkloch verwirft den erkannten Gang nicht", gap.developmentM)
    }

    @Test
    fun `nach einer Pause schwingt der Trainer neu ein, der Gang gilt weiter`() {
        val fit = fit().roll(gear(16), 10)
        fit.restart()
        repeat(3) { fit.add(400, 90.0) } // Übergang, zählt nicht
        assertEquals(5.51, fit.developmentM!!, 0.03)
        fit.roll(gear(14), 3)
        assertEquals(6.30, fit.developmentM!!, 0.03)
    }

    @Test
    fun `Handkorrektur kommt auf die gerechnete Steigung und bleibt beim Schalten`() {
        val fit = fit().roll(gear(16), 8)
        fit.adjust(0.5)
        assertEquals(4.6, fit.startGradePct, 1e-9)
        val lead = fit.leadIn()
        assertTrue("schwerer als erwartet: ${lead.expectedW} W", lead.expectedW!! in 530..550)
        assertEquals("der Gang passt trotzdem", GearStatus.FITS, lead.status)
        fit.roll(gear(14), 5)
        assertEquals(3.2, fit.startGradePct, 1e-9)
        val unmeasured = fit().apply { adjust(-1.0) }
        assertEquals(2.0, unmeasured.startGradePct, 1e-9)
    }

    @Test
    fun `Handkorrektur bleibt in den Grenzen des Trainers, auch wenn danach geschaltet wird`() {
        val fit = fit().roll(gear(16), 8)
        repeat(20) { fit.adjust(1.0) }
        assertEquals(15.0, fit.startGradePct, 1e-9)
        fit.adjust(-1.0)
        assertEquals("zurück geht es sofort", 14.0, fit.startGradePct, 1e-9)
        fit.adjust(1.0)
        fit.roll(gear(24), 5)
        assertEquals(15.0, fit.startGradePct, 1e-9)
        repeat(30) { fit.adjust(-1.0) }
        assertEquals(-5.0, fit.startGradePct, 1e-9)
    }

    /**
     * Rad mit Schwungmasse gegen den Vorlauf: Der Trainer rechnet mit anderer Masse und anderem Luftwiderstand als die App,
     * die Messwerte rauschen und hinken nach, der Tritt schwankt, jeder Zweite schaltet noch einmal.
     *
     * @return Leistung, die am Ende bei Zieltrittfrequenz wirklich anliegt; `null`, wenn kein Gang erkannt wurde
     */
    private fun ride(random: Random, goal: FreeLoad): Double? {
        fun between(a: Double, b: Double) = a + (b - a) * random.nextDouble()
        val bike = PhysicsParams(massKg = between(72.0, 98.0), crr = 0.004 * between(0.8, 1.25), cdA = 0.32 * between(0.85, 1.25))
        val inertia = between(12.0, 85.0)
        val noise = between(0.02, 0.08)
        val wanderSd = between(0.6, 2.2)
        val gears = SimGear.ALL.subList(1, 8)
        var index = random.nextInt(gears.size)
        val shiftAt = if (random.nextBoolean()) between(2.0, 20.0) else Double.MAX_VALUE
        val shiftTo = (index + if (random.nextBoolean()) 1 else -1).coerceIn(gears.indices)
        val startRpm = between(80.0, 96.0)
        val endRpm = if (random.nextDouble() < 0.7) startRpm + 3 * random.nextGaussian() else between(58.0, 78.0)
        val reaction = between(0.0, 5.0)
        val fit = GearFit(goal, physics)

        var rpm = startRpm
        var wander = 0.0
        var speed = gears[index].developmentM * rpm / 60
        fun drag(v: Double) = bike.climbPowerW(v, 0.0) * (1 - bike.drivetrainLoss) / v
        var force = 125.0 / speed // aus dem ERG-Modus
        var felt = force
        var shownW = 125.0
        var shownRpm = rpm
        var t = 0.0
        for (second in 1..24) {
            repeat(20) {
                t += DT
                if (t >= shiftAt && index != shiftTo) {
                    speed *= gears[shiftTo].developmentM / gears[index].developmentM
                    index = shiftTo
                }
                wander += -wander * DT / 4 + wanderSd * sqrt(2 * DT / 4) * random.nextGaussian()
                if (t > reaction) rpm += (endRpm - rpm) * DT / 2.5
                val wanted = gears[index].developmentM * (rpm + wander) / 60
                felt += (drag(speed) - felt) * DT / 0.6
                force += ((felt + inertia * (wanted - speed) / 1.2).coerceAtLeast(0.0) - force) * DT / 0.35
                speed = (speed + (force - drag(speed)) / inertia * DT).coerceAtLeast(0.3)
                shownW += (force * speed - shownW) * DT / 0.5
                shownRpm += (speed / gears[index].developmentM * 60 - shownRpm) * DT / 0.3
            }
            fit.add((shownW * (1 + noise * random.nextGaussian())).roundToInt().coerceAtLeast(0), (2 * shownRpm).roundToInt() / 2.0)
        }
        if (fit.developmentM == null) return null
        return bike.climbPowerW(gears[index].developmentM * goal.cadenceRpm!! / 60, fit.startGradePct)
    }

    @Test
    fun `auch am traegen, rauschenden Rad trifft die Startsteigung in aller Regel`() {
        val random = Random(42)
        for (goal in listOf(sprint, trial)) {
            val rides = List(500) { ride(random, goal) }
            val missed = rides.count { it == null }
            assertTrue("$missed von 500 ohne Gang", missed <= 10)
            val off = rides.filterNotNull().map { abs(it / goal.expectedW - 1) }
            val within20 = off.count { it <= 0.20 } / off.size.toDouble()
            assertTrue("${goal.expectedW} W: ${(100 * within20).roundToInt()} % innerhalb ±20 %", within20 >= 0.85)
            // Zum Vergleich die feste Startsteigung des Plans: In den meisten Gängen liegt sie weit daneben
            val fixed = SimGear.ALL.subList(1, 8).count {
                abs(physics.climbPowerW(it.developmentM * goal.cadenceRpm!! / 60, goal.gradePct) / goal.expectedW - 1) <= 0.20
            }
            assertTrue("$fixed von 7 Gängen", fixed <= 2)
        }
    }

    private companion object {
        const val DT = 0.05
    }
}
