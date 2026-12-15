package de.ergcockpit.core.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedModelTest {

    @Test
    fun `konvergiert gegen die analytische stationaere Loesung`() {
        for (power in listOf(80.0, 150.0, 220.0, 350.0)) {
            val model = SpeedModel()
            val expected = model.steadyStateSpeed(power)
            repeat(900) { model.step(power) }
            assertEquals("P = $power W", expected, model.speed, 0.01)
            // Gegenprobe: an der stationären Lösung gleichen sich Antrieb und Widerstand aus
            val pEff = power * (1.0 - model.params.drivetrainLoss)
            assertEquals(pEff, model.resistPower(expected), 1e-6)
        }
    }

    @Test
    fun `stationaere Geschwindigkeit liegt im plausiblen Bereich`() {
        val v200 = SpeedModel().steadyStateSpeed(200.0) * 3.6
        assertTrue("200 W ergeben $v200 km/h", v200 in 30.0..36.0)
    }

    @Test
    fun `Start aus dem Stand ohne Division durch Null`() {
        val model = SpeedModel()
        val v1 = model.step(200.0)
        assertTrue(v1.isFinite() && v1 > 0.0)
        var last = v1
        repeat(30) {
            val v = model.step(200.0)
            assertTrue("Geschwindigkeit steigt monoton", v >= last)
            last = v
        }
        assertTrue(model.distance > 0.0 && model.distance.isFinite())
    }

    @Test
    fun `Stillstand ohne Leistung bleibt Stillstand`() {
        val model = SpeedModel()
        repeat(10) { model.step(0.0) }
        assertEquals(0.0, model.speed, 0.0)
        assertEquals(0.0, model.distance, 0.0)
    }

    @Test
    fun `Ausrollen bei P gleich 0 faellt monoton bis zum Stand`() {
        val model = SpeedModel()
        repeat(600) { model.step(250.0) }
        val start = model.speed
        var last = start
        var distanceBefore = model.distance
        var seconds = 0
        while (model.speed > 0.0 && seconds < 3600) {
            val v = model.step(0.0)
            assertTrue("Geschwindigkeit fällt monoton", v <= last)
            assertTrue("Distanz wächst monoton", model.distance >= distanceBefore)
            last = v
            distanceBefore = model.distance
            seconds++
        }
        assertEquals(0.0, model.speed, 0.0)
        assertTrue("Ausrollen dauert realistisch lange ($seconds s)", seconds in 60..600)
        assertTrue(start > 9.0)
    }

    @Test
    fun `ungueltige Eingaben veraendern den Zustand nicht unkontrolliert`() {
        val model = SpeedModel()
        model.step(Double.NaN)
        model.step(-50.0)
        model.step(200.0, 0.0)
        assertEquals(0.0, model.speed, 0.0)
        model.step(200.0, 0.1)
        assertTrue(model.speed.isFinite() && model.speed > 0.0)
    }

    @Test
    fun `Teilschritte und Sekundentakt liefern dieselbe Distanz`() {
        val a = SpeedModel()
        val b = SpeedModel()
        repeat(120) { a.step(180.0, 1.0) }
        repeat(480) { b.step(180.0, 0.25) }
        assertEquals(a.distance, b.distance, 1e-6)
        assertEquals(a.speed, b.speed, 1e-9)
    }
}
