package de.ergcockpit.core.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Einfaches HF-Streckenmodell: stationäre HF linear in der Leistung, Verzögerung erster Ordnung
 * (Zeitkonstante [tau]) plus Totzeit (Trainer-Ansprechzeit).
 */
private class HeartPlant(
    var rest: Double = 60.0,
    private val gainBpmPerW: Double = 0.5,
    private val tau: Double = 30.0,
    deadTimeS: Int = 4,
    startPowerW: Double = 0.0,
) {
    private val delay = ArrayDeque<Double>().apply { repeat(deadTimeS) { addLast(startPowerW) } }
    var hr: Double = rest + gainBpmPerW * startPowerW
        private set

    fun step(powerW: Double): Double {
        delay.addLast(powerW)
        val delayed = delay.removeFirst()
        val steady = rest + gainBpmPerW * delayed
        hr += (steady - hr) / tau
        return hr
    }
}

class HrPlusControllerTest {

    private fun reversals(values: List<Double>): Int {
        var count = 0
        var lastDirection = 0
        for (i in 1 until values.size) {
            val d = values[i] - values[i - 1]
            val direction = if (d > 1e-9) 1 else if (d < -1e-9) -1 else 0
            if (direction != 0) {
                if (lastDirection != 0 && direction != lastDirection) count++
                lastDirection = direction
            }
        }
        return count
    }

    @Test
    fun `Totzone - unter der Grenze bleibt die Sollleistung unangetastet`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 145))
        val plant = HeartPlant(startPowerW = 150.0) // stationär 135 bpm
        repeat(900) {
            val out = controller.update(150.0, plant.step(150.0), active = true)
            assertEquals(0.0, out.reductionW, 0.0)
            assertEquals(LimiterState.IDLE, out.state)
        }
        assertEquals(0, controller.throttledSeconds)
    }

    @Test
    fun `knapp ueber der Grenze innerhalb der Totzone wird nicht gedrosselt`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 145, deadbandBpm = 0.5))
        repeat(600) {
            val out = controller.update(200.0, 145.4, active = true)
            assertEquals(0.0, out.reductionW, 0.0)
        }
    }

    @Test
    fun `drosselt schrittweise und ohne Schwingen bei 30 s HF-Traegheit`() {
        val cfg = HrPlusConfig(limitBpm = 150)
        val controller = HrPlusController(cfg)
        val base = 200.0
        val plant = HeartPlant(startPowerW = base) // stationär 160 bpm, Grenze 150 → ca. 20 W zu viel
        val targets = ArrayList<Double>()
        val heartRates = ArrayList<Double>()
        var power = base
        var lastChangeAt = -1000
        repeat(1800) { t ->
            val hr = plant.step(power)
            val out = controller.update(base, hr, active = true)
            val target = base - out.reductionW
            if (targets.isNotEmpty() && target != targets.last()) {
                val step = target - targets.last()
                if (step < 0) {
                    assertTrue("Drosselschritt $step W zu groß", -step <= cfg.maxStepDownW + 1e-9)
                    assertTrue("Drosselschritte zu dicht (${t - lastChangeAt} s)", t - lastChangeAt >= cfg.stepDownIntervalS)
                } else {
                    assertTrue("Anhebeschritt $step W zu groß", step <= cfg.maxStepUpW + 1e-9)
                }
                lastChangeAt = t
            }
            targets.add(target)
            heartRates.add(hr)
            power = target
        }
        assertTrue("höchstens zwei Richtungswechsel, waren ${reversals(targets)}", reversals(targets) <= 2)

        val tailTargets = targets.takeLast(600)
        assertTrue(
            "Sollleistung steht in den letzten 10 min praktisch still",
            tailTargets.max() - tailTargets.min() <= 2 * cfg.stepUpW,
        )
        val tailHr = heartRates.takeLast(600)
        assertTrue("HF bleibt unter Grenze + 1", tailHr.max() <= cfg.limitBpm + 1.0)
        assertTrue(
            "HF wird nicht unnötig weit gedrückt (min ${tailHr.min()})",
            tailHr.min() >= cfg.limitBpm - cfg.recoverBufferBpm - 2.5,
        )
        assertTrue(controller.throttledSeconds > 1000)
        assertTrue(controller.peakReductionW in 15.0..32.0)
    }

    @Test
    fun `Leistungs-Floor wird nie unterschritten`() {
        val cfg = HrPlusConfig(limitBpm = 100, floorWatts = 80.0, floorFraction = 0.60)
        val controller = HrPlusController(cfg)
        val base = 200.0
        val plant = HeartPlant(startPowerW = base)
        var power = base
        var lastState = LimiterState.IDLE
        repeat(3600) {
            val out = controller.update(base, plant.step(power), active = true)
            power = base - out.reductionW
            assertTrue("Soll $power W unter Floor", power >= 120.0 - 1e-9)
            assertEquals(120.0, out.floorW, 1e-9)
            lastState = out.state
        }
        assertEquals(120.0, power, 1e-9)
        assertEquals(LimiterState.AT_FLOOR, lastState)
    }

    @Test
    fun `absoluter Floor greift, wenn er ueber dem prozentualen liegt`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 100, floorWatts = 110.0, floorFraction = 0.5))
        var power = 150.0
        repeat(1200) {
            val out = controller.update(150.0, 150.0, active = true)
            power = 150.0 - out.reductionW
        }
        assertEquals(110.0, power, 1e-9)
        // Liegt das Soll ohnehin unter dem Floor, wird gar nicht gedrosselt.
        val low = HrPlusController(HrPlusConfig(limitBpm = 100, floorWatts = 110.0))
        repeat(300) { assertEquals(0.0, low.update(90.0, 150.0, active = true).reductionW, 0.0) }
    }

    @Test
    fun `Hysterese - angehoben wird erst stabil unter dem Puffer und nur langsam`() {
        val cfg = HrPlusConfig(limitBpm = 150, recoverBufferBpm = 3.0)
        val controller = HrPlusController(cfg)
        val base = 200.0
        val plant = HeartPlant(startPowerW = base)
        var power = base
        repeat(1200) { power = base - controller.update(base, plant.step(power), active = true).reductionW }
        val throttled = power
        assertTrue(throttled < base - 10.0)

        // HF zwischen Puffer und Grenze: nichts passiert.
        repeat(300) {
            val out = controller.update(base, 148.5, active = true)
            assertEquals(base - throttled, out.reductionW, 1e-9)
            assertEquals(LimiterState.HOLDING, out.state)
        }

        // Kühlung an: die HF fällt deutlich. Die Leistung kommt in kleinen Schritten zurück.
        plant.rest -= 12.0
        val targets = ArrayList<Double>()
        var lastChangeAt = -1000
        var firstRiseAt = -1
        repeat(1500) { t ->
            val out = controller.update(base, plant.step(power), active = true)
            val target = base - out.reductionW
            if (targets.isNotEmpty() && target != targets.last()) {
                val step = target - targets.last()
                assertTrue("es wird nur angehoben", step > 0)
                assertTrue("Anhebeschritt $step W zu groß", step <= cfg.maxStepUpW + 1e-9)
                assertTrue("Anhebeschritte zu dicht", t - lastChangeAt >= cfg.stepUpIntervalS)
                if (firstRiseAt < 0) firstRiseAt = t
                lastChangeAt = t
            }
            assertTrue("nie über Original-Soll", target <= base + 1e-9)
            targets.add(target)
            power = target
        }
        assertTrue("erster Anhebeschritt frühestens nach der Stabilitätszeit", firstRiseAt >= cfg.recoverStableS)
        assertTrue("Leistung wurde zurückgeführt", targets.last() > throttled + 5.0)
    }

    @Test
    fun `isolierte HF-Spikes fuehren nie zu einer Drosselung`() {
        // Der Regler bekommt bewusst nur den gefilterten Wert; Aussetzer (null) hält er aus.
        val filter = HrSpikeFilter()
        val controller = HrPlusController(HrPlusConfig(limitBpm = 145))
        var spikes = 0
        repeat(1800) { t ->
            val phase = t % 60
            val raw = when {
                phase == 10 -> 195 // Einzelspike
                phase in 30..32 -> 188 // drei Sekunden
                t % 300 in 200..205 -> 210 // sechs Sekunden
                phase == 45 -> 0 // Aussetzer als Nullwert
                else -> 140 + (t % 3) - 1
            }
            val filtered = filter.accept(raw)
            if (filtered.rejected) spikes++
            val out = controller.update(200.0, filtered.bpm, active = true)
            assertEquals("Drosselung bei t=$t", 0.0, out.reductionW, 0.0)
        }
        assertTrue("Spikes wurden erkannt ($spikes)", spikes > 100)
        assertEquals(0, controller.throttledSeconds)
    }

    @Test
    fun `ohne Filter wuerde derselbe Spike drosseln - der Filter ist noetig`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 145))
        var reduced = false
        repeat(120) { t ->
            val raw = if (t in 60..63) 200.0 else 140.0
            if (controller.update(200.0, raw, active = true).reductionW > 0.0) reduced = true
        }
        assertTrue(reduced)
    }

    @Test
    fun `HF-Ausfall friert die Drosselung ein`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 150))
        repeat(120) { controller.update(200.0, 158.0, active = true) }
        val before = controller.reductionW
        assertTrue(before > 0.0)
        repeat(180) {
            val out = controller.update(200.0, null, active = true)
            assertEquals(before, out.reductionW, 1e-9)
        }
        assertEquals(LimiterState.FROZEN, controller.update(200.0, null, active = true).state)
    }

    @Test
    fun `Intervallwechsel - niedrigeres Soll loescht die Drosselung, Abschalten ebenso`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 150))
        repeat(200) { controller.update(250.0, 160.0, active = true) }
        assertTrue(controller.reductionW > 10.0)
        // Erholungsintervall weit unter der gedrosselten Leistung
        val recovery = controller.update(120.0, 160.0, active = true)
        assertTrue("im Erholungsintervall beginnt die Drosselung neu", recovery.reductionW <= 5.0)

        repeat(200) { controller.update(250.0, 160.0, active = true) }
        val off = controller.update(250.0, 160.0, active = false)
        assertEquals(0.0, off.reductionW, 0.0)
        assertEquals(LimiterState.OFF, off.state)
    }

    @Test
    fun `aehnlich hohes Folgeintervall behaelt die Drosselung`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 150))
        repeat(200) { controller.update(200.0, 158.0, active = true) }
        val before = controller.reductionW
        val next = controller.update(205.0, 151.0, active = true)
        assertTrue(abs(next.reductionW - before) <= 5.0 && next.reductionW >= before)
    }

    // ---------- Regelung in beide Richtungen (mit Leistungs-Obergrenze) ----------

    /** Fährt Regler und Strecke gemeinsam und liefert je Sekunde (Sollleistung, geglättete HF, Zustand). */
    private fun drive(
        controller: HrPlusController,
        plant: HeartPlant,
        base: Double,
        seconds: Int,
        startPower: Double = base,
    ): List<Triple<Double, Double?, LimiterState>> {
        var power = startPower
        return (0 until seconds).map {
            val out = controller.update(base, plant.step(power), active = true)
            power = base - out.reductionW
            Triple(power, out.smoothedHr, out.state)
        }
    }

    @Test
    fun `haelt die HF an der Grenze - hebt ueber das Workout-Soll an, wenn die HF stabil darunter liegt`() {
        val cfg = HrPlusConfig(limitBpm = 150, boostCeilingW = 260.0)
        val controller = HrPlusController(cfg)
        val base = 150.0
        val plant = HeartPlant(startPowerW = base) // stationär 135 bpm, 15 unter der Grenze
        val run = drive(controller, plant, base, 1800)

        val targets = run.map { it.first }
        assertTrue("Leistung wurde über das Soll angehoben (${targets.last()} W)", targets.last() > base + 15.0)
        assertTrue("nie über der Obergrenze", targets.all { it <= 260.0 + 1e-9 })
        val changes = targets.zipWithNext().mapIndexedNotNull { i, (a, b) -> if (a != b) (i + 1) to (b - a) else null }
        assertTrue("nur kleine Anhebeschritte: ${changes.map { it.second }}", changes.all { it.second > 0 && it.second <= cfg.maxStepUpW + 1e-9 })
        assertTrue("Anhebeschritte nicht dichter als ${cfg.stepUpIntervalS} s", changes.zipWithNext().all { (a, b) -> b.first - a.first >= cfg.stepUpIntervalS })
        assertEquals("kein Schwingen", 0, reversals(targets))

        val hr = run.mapNotNull { it.second }
        assertTrue("HF überschießt die Grenze nicht (max ${hr.max()})", hr.max() <= cfg.limitBpm + cfg.deadbandBpm + 0.5)
        val tail = hr.takeLast(300)
        assertTrue("HF liegt am Ende im Zielkorridor (${tail.min()}…${tail.max()})", tail.min() >= cfg.limitBpm - cfg.recoverBufferBpm - 1.0)
        assertEquals(LimiterState.HOLDING, run.last().third)
        assertTrue(run.any { it.third == LimiterState.BOOSTING })
        assertTrue(controller.throttledSeconds > 600)
    }

    @Test
    fun `Anheben endet an der Leistungs-Obergrenze`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 150, boostCeilingW = 165.0))
        val run = drive(controller, HeartPlant(startPowerW = 150.0), 150.0, 1500)
        assertEquals(165.0, run.last().first, 1e-9)
        assertEquals(LimiterState.AT_CEILING, run.last().third)
        assertTrue(run.all { it.first <= 165.0 + 1e-9 })
    }

    @Test
    fun `liegt das Workout-Soll schon ueber der Obergrenze, wird nicht angehoben und nicht gesenkt`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 190, boostCeilingW = 200.0))
        val run = drive(controller, HeartPlant(startPowerW = 220.0), 220.0, 900) // stationär 170 bpm, weit unter der Grenze
        assertTrue(run.all { it.first == 220.0 })
    }

    @Test
    fun `kein Anheben, solange die HF noch steigt`() {
        val controller = HrPlusController(HrPlusConfig(limitBpm = 150, boostCeilingW = 260.0))
        val plant = HeartPlant() // startet in Ruhe bei 60 bpm
        val run = drive(controller, plant, 150.0, 240)
        // Die HF klettert nach dem Antritt noch (Zeitkonstante 30 s): in dieser Phase bleibt das Soll stehen
        val firstBoost = run.indexOfFirst { it.first > 150.0 }
        assertTrue("erstes Anheben erst nach dem Einschwingen (Sekunde $firstBoost)", firstBoost < 0 || firstBoost >= 90)
        assertTrue(run.take(90).all { it.first == 150.0 })
    }

    @Test
    fun `beide Richtungen - erst drosseln, nach Abkuehlung wieder bis an die Grenze anheben`() {
        val cfg = HrPlusConfig(limitBpm = 150, boostCeilingW = 260.0)
        val controller = HrPlusController(cfg)
        val base = 200.0
        val plant = HeartPlant(startPowerW = base) // stationär 160 bpm → es muss gedrosselt werden
        val first = drive(controller, plant, base, 1200)
        val throttled = first.last().first
        assertTrue(throttled < base - 10.0)

        plant.rest -= 20.0 // deutliche Kühlung: bei 200 W wären es jetzt nur noch 140 bpm
        val second = drive(controller, plant, base, 2400, startPower = throttled)
        assertTrue("Leistung liegt am Ende über dem Workout-Soll (${second.last().first} W)", second.last().first > base + 5.0)
        val tail = second.takeLast(300).mapNotNull { it.second }
        assertTrue("HF wieder an der Grenze (${tail.min()}…${tail.max()})", tail.min() >= cfg.limitBpm - cfg.recoverBufferBpm - 1.0 && tail.max() <= cfg.limitBpm + cfg.deadbandBpm + 0.5)
        assertTrue("höchstens eine Richtungsumkehr nach der Kühlung", reversals(second.map { it.first }) <= 1)
    }

    @Test
    fun `Intervallwechsel setzt eine Anhebung zurueck, eine Rampe nicht`() {
        val cfg = HrPlusConfig(limitBpm = 150, boostCeilingW = 260.0)
        val controller = HrPlusController(cfg)
        val plant = HeartPlant(startPowerW = 150.0)
        val run = drive(controller, plant, 150.0, 900)
        val boosted = run.last().first
        assertTrue(boosted > 160.0)

        // Rampe: das Soll steigt um 0,1 W je Sekunde – die Anhebung bleibt erhalten
        var base = 150.0
        var power = boosted
        repeat(60) {
            base += 0.1
            val out = controller.update(base, plant.step(power), active = true)
            assertTrue("Anhebung bleibt in der Rampe", out.reductionW < -5.0)
            power = base - out.reductionW
        }
        // Sprung auf ein hartes Intervall: wieder genau das Workout-Soll
        val jump = controller.update(250.0, plant.step(power), active = true)
        assertEquals(0.0, jump.reductionW, 0.0)
        // und ebenso beim Sprung nach unten
        val c2 = HrPlusController(cfg)
        val p2 = HeartPlant(startPowerW = 150.0)
        val boosted2 = drive(c2, p2, 150.0, 900).last().first
        assertTrue(boosted2 > 160.0)
        assertEquals(0.0, c2.update(100.0, p2.step(boosted2), active = true).reductionW, 0.0)
    }

    @Test
    fun `ohne Treten wird nie angehoben und eine Anhebung faellt weg`() {
        val cfg = HrPlusConfig(limitBpm = 150, boostCeilingW = 260.0)
        // Steht das Rad, sinkt der Puls weit unter die Grenze: das ist kein Grund, das Soll hochzuziehen
        val idle = HrPlusController(cfg)
        val stopped = (1..600).map { idle.update(150.0, 60.0, active = true, pedaling = false) }
        assertTrue(stopped.all { it.reductionW == 0.0 })
        assertTrue(stopped.none { it.state == LimiterState.BOOSTING })

        // Wer mitten in einer Anhebung aufhört zu treten, findet danach wieder das Workout-Soll vor
        val controller = HrPlusController(cfg)
        val plant = HeartPlant(startPowerW = 150.0)
        assertTrue(drive(controller, plant, 150.0, 900).last().first > 160.0)
        assertEquals(0.0, controller.update(150.0, plant.step(0.0), active = true, pedaling = false).reductionW, 0.0)
        // Nach dem Wiederantritt beginnt die Wartezeit (stabil unter der Grenze) von vorn
        val resumed = (1..15).map { controller.update(150.0, 130.0, active = true, pedaling = true) }
        assertTrue(resumed.all { it.reductionW == 0.0 })

        // Eine Drosselung bleibt im Stand erhalten, sie wird nur nicht zurückgeführt
        val hot = HrPlusController(cfg)
        repeat(120) { hot.update(200.0, 160.0, active = true) }
        val reduced = hot.reductionW
        assertTrue(reduced > 5.0)
        repeat(300) { hot.update(200.0, 120.0, active = true, pedaling = false) }
        assertEquals(reduced, hot.reductionW, 1e-9)
    }

    @Test
    fun `nach einem Sollsprung wird erst nach der Einschwingzeit ueber das Soll angehoben`() {
        val cfg = HrPlusConfig(limitBpm = 150, boostCeilingW = 300.0)
        val controller = HrPlusController(cfg)
        // Vorlauf in einem leichteren Abschnitt, HF konstant und weit unter der Grenze
        repeat(300) { controller.update(120.0, 110.0, active = true) }
        controller.update(200.0, 110.0, active = true) // Intervallbeginn
        val start = (2..cfg.boostSettleS - 1).map { controller.update(200.0, 110.0, active = true) }
        assertTrue("keine Anhebung in den ersten ${cfg.boostSettleS} s", start.all { it.reductionW == 0.0 })
        val later = (1..60).map { controller.update(200.0, 110.0, active = true) }
        assertTrue("danach wird angehoben", later.last().reductionW < 0.0)
    }

    @Test
    fun `HF-Ausfall nimmt eine Anhebung zurueck, Abschalten ebenso`() {
        val cfg = HrPlusConfig(limitBpm = 150, boostCeilingW = 260.0)
        val controller = HrPlusController(cfg)
        val plant = HeartPlant(startPowerW = 150.0)
        assertTrue(drive(controller, plant, 150.0, 900).last().first > 160.0)

        // Kurzer Aussetzer: der Stand wird gehalten
        val short = (1..cfg.sensorTimeoutS).map { controller.update(150.0, null, active = true) }
        assertTrue(short.all { it.reductionW < -5.0 })
        // Länger ohne Signal: nie blind über dem Workout-Soll fahren
        val long = (1..5).map { controller.update(150.0, null, active = true) }
        assertEquals(0.0, long.last().reductionW, 0.0)

        // Abschalten per Taste: sofort wieder die reine ERG-Leistung
        val c2 = HrPlusController(cfg)
        val p2 = HeartPlant(startPowerW = 150.0)
        assertTrue(drive(c2, p2, 150.0, 900).last().first > 160.0)
        val off = c2.update(150.0, 140.0, active = false)
        assertEquals(0.0, off.reductionW, 0.0)
        assertEquals(LimiterState.OFF, off.state)
    }
}
