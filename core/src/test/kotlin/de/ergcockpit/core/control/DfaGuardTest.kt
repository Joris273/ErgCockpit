package de.ergcockpit.core.control

import de.ergcockpit.core.dsp.robust.Alpha1Quality.GOOD
import de.ergcockpit.core.dsp.robust.Alpha1Quality.INVALID
import de.ergcockpit.core.dsp.robust.Alpha1Quality.LIMITED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DfaGuardTest {

    @Test
    fun `drosselt erst nach stabiler Unterschreitung`() {
        val guard = DfaGuard(DfaGuardConfig(targetAlpha = 0.75, stableLowS = 60, stepDownIntervalS = 30))
        repeat(59) { assertEquals(0.0, guard.update(0.70, GOOD, 100.0, true).reductionW, 0.0) }
        assertEquals(3.0, guard.update(0.70, GOOD, 100.0, true).reductionW, 1e-9)
        repeat(29) { guard.update(0.70, GOOD, 100.0, true) }
        assertEquals(6.0, guard.update(0.70, GOOD, 100.0, true).reductionW, 1e-9)
    }

    @Test
    fun `eingeschraenkte Qualitaet zaehlt mit`() {
        val guard = DfaGuard(DfaGuardConfig(targetAlpha = 0.75, stableLowS = 60, stepDownIntervalS = 30))
        repeat(59) { guard.update(0.70, LIMITED, 100.0, true) }
        assertEquals(3.0, guard.update(0.70, LIMITED, 100.0, true).reductionW, 1e-9)
    }

    @Test
    fun `dominierender Atemrhythmus friert ein statt zu drosseln (Befund H3)`() {
        val guard = DfaGuard()
        // Z1-Fahrt wie beispiel.fit: α1 um 0,65, fast jedes Fenster „Atemrhythmus dominiert“
        repeat(600) {
            val out = guard.update(0.65, LIMITED, 100.0, true, rhythmDominates = true)
            assertEquals(0.0, out.reductionW, 0.0)
            assertEquals(LimiterState.IDLE, out.state)
        }
        // eine bestehende Drosselung wird gehalten, nicht verändert
        repeat(200) { guard.update(0.60, GOOD, 100.0, true) }
        val reduced = guard.reductionW
        assertTrue(reduced > 0.0)
        repeat(600) { assertEquals(reduced, guard.update(0.95, LIMITED, 100.0, true, rhythmDominates = true).reductionW, 1e-9) }
        assertEquals(LimiterState.FROZEN, guard.update(0.95, LIMITED, 100.0, true, rhythmDominates = true).state)
        // abschaltbar über die Konfiguration: dann zählt das Fenster wie bisher mit
        val old = DfaGuard(DfaGuardConfig(freezeOnRhythmDominance = false))
        repeat(60) { old.update(0.65, LIMITED, 100.0, true, rhythmDominates = true) }
        assertEquals(3.0, old.reductionW, 1e-9)
    }

    @Test
    fun `kurzer Einbruch drosselt nicht`() {
        val guard = DfaGuard()
        repeat(20) {
            repeat(40) { guard.update(0.70, GOOD, 100.0, true) }
            repeat(10) { guard.update(0.80, GOOD, 100.0, true) }
        }
        assertEquals(0.0, guard.reductionW, 0.0)
    }

    @Test
    fun `bei ungueltiger Qualitaet oder fehlendem Wert bleibt der Stand eingefroren`() {
        val guard = DfaGuard()
        repeat(200) { guard.update(0.60, INVALID, 100.0, true) }
        assertEquals(0.0, guard.reductionW, 0.0)
        repeat(200) { guard.update(0.60, GOOD, 100.0, true) }
        val reduced = guard.reductionW
        assertTrue(reduced > 0.0)
        repeat(300) {
            assertEquals(reduced, guard.update(0.95, INVALID, 100.0, true).reductionW, 1e-9)
            assertEquals(reduced, guard.update(null, null, 100.0, true).reductionW, 1e-9)
        }
        assertEquals(LimiterState.FROZEN, guard.update(null, null, 100.0, true).state)
    }

    @Test
    fun `hebt erst ueber Ziel plus Hysterese und nur langsam wieder an`() {
        val guard = DfaGuard()
        repeat(400) { guard.update(0.60, GOOD, 100.0, true) }
        val reduced = guard.reductionW
        repeat(600) { assertEquals(reduced, guard.update(0.78, GOOD, 100.0, true).reductionW, 1e-9) }
        repeat(119) { assertEquals(reduced, guard.update(0.90, GOOD, 100.0, true).reductionW, 1e-9) }
        assertEquals(reduced - 2.0, guard.update(0.90, GOOD, 100.0, true).reductionW, 1e-9)
        repeat(3000) { guard.update(0.90, GOOD, 100.0, true) }
        assertEquals(0.0, guard.reductionW, 0.0)
    }

    @Test
    fun `Spielraum begrenzt die Drosselung und Abschalten setzt sie zurueck`() {
        val guard = DfaGuard()
        repeat(3000) { guard.update(0.50, GOOD, 10.0, true) }
        assertEquals(10.0, guard.reductionW, 1e-9)
        assertEquals(LimiterState.AT_FLOOR, guard.update(0.50, GOOD, 10.0, true).state)
        assertEquals(0.0, guard.update(0.50, GOOD, 10.0, false).reductionW, 0.0)
    }
}
