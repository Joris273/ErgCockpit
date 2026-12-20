package de.ergcockpit.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeldValueTest {

    @Test
    fun `haelt den letzten Wert bis zur Grenze, danach leer`() {
        val held = HeldValue(15_000)
        assertNull(held.update(null, 0))
        assertEquals(18.0, held.update(18.0, 1_000)!!, 0.0)
        assertEquals(18.0, held.update(null, 10_000)!!, 0.0)
        assertEquals("genau 15 s alt gilt noch", 18.0, held.update(null, 16_000)!!, 0.0)
        assertNull("mehr als 15 s ohne gültigen Wert", held.update(null, 16_001))
        assertNull("bleibt leer", held.update(null, 17_000))
        assertEquals("ein neuer Wert erscheint sofort", 21.5, held.update(21.5, 18_000)!!, 0.0)
    }

    @Test
    fun `neuer gueltiger Wert ersetzt den gehaltenen und startet die Frist neu`() {
        val held = HeldValue(15_000)
        held.update(18.0, 0)
        held.update(20.0, 10_000)
        assertEquals(20.0, held.update(null, 24_000)!!, 0.0)
        assertNull(held.update(null, 25_001))
    }

    @Test
    fun `Zeitsprung zurueck verwirft den alten Wert`() {
        val held = HeldValue(15_000)
        held.update(18.0, 100_000)
        assertNull(held.update(null, 50_000))
    }
}
