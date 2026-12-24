package de.ergcockpit.core.sound

import de.ergcockpit.core.engine.LoadChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CueSoundsTest {

    private fun pitch(change: LoadChange, secondsLeft: Int) = CueSounds.countIn(change, secondsLeft)!!.single().frequencyHz

    /** Grundfrequenz aus den Nulldurchgängen des ersten Zehntels (dort ist der Ton noch laut). */
    private fun measuredHz(pcm: ShortArray): Double {
        val n = pcm.size / 2
        var crossings = 0
        for (i in 1 until n) if ((pcm[i - 1] < 0) != (pcm[i] < 0)) crossings++
        return crossings / 2.0 / (n.toDouble() / CueSounds.SAMPLE_RATE)
    }

    @Test
    fun `vor mehr Last steigen die Einzaehltoene an, vor weniger Last fallen sie ab`() {
        val up = listOf(3, 2, 1).map { pitch(LoadChange.UP, it) }
        assertTrue("steigend: $up", up[0] < up[1] && up[1] < up[2])
        val down = listOf(3, 2, 1).map { pitch(LoadChange.DOWN, it) }
        assertTrue("fallend: $down", down[0] > down[1] && down[1] > down[2])
        assertEquals("das Workout-Ende klingt wie Last weg", down, listOf(3, 2, 1).map { pitch(LoadChange.END, it) })
        // der lange Ton im Augenblick des Wechsels setzt die Richtung fort
        assertTrue(CueSounds.stepStart(LoadChange.UP).first().frequencyHz > up.last())
        assertTrue(CueSounds.stepStart(LoadChange.DOWN).first().frequencyHz < down.last())
    }

    @Test
    fun `vor einer neuen Testphase fallen fuenf Schlaege, die letzten drei wie sonst`() {
        for (change in listOf(LoadChange.UP, LoadChange.DOWN)) {
            val beats = (5 downTo 1).map { CueSounds.countIn(change, it, phaseChange = true)!!.single().frequencyHz }
            val usual = (3 downTo 1).map { pitch(change, it) }
            assertEquals(listOf(usual.first(), usual.first()) + usual, beats)
        }
        assertNull(CueSounds.countIn(LoadChange.UP, 6, phaseChange = true))
    }

    @Test
    fun `eingezaehlt werden nur die letzten drei Sekunden und nur echte Lastwechsel`() {
        assertNull(CueSounds.countIn(LoadChange.UP, 5))
        assertNull(CueSounds.countIn(LoadChange.UP, 4))
        assertNull(CueSounds.countIn(LoadChange.UP, 0))
        assertNotNull(CueSounds.countIn(LoadChange.UP, 3))
        for (s in 1..5) assertNull(CueSounds.countIn(LoadChange.SAME, s))
        // ohne Lastwechsel gibt es nur einen kurzen Ton zum neuen Abschnitt
        val same = CueSounds.stepStart(LoadChange.SAME).single()
        assertTrue(same.durationMs < CueSounds.stepStart(LoadChange.UP).first().durationMs / 2)
    }

    @Test
    fun `gerenderter Ton hat die richtige Laenge und Tonhoehe`() {
        val note = Note(440.0, 400)
        val pcm = CueSounds.render(listOf(note))
        assertEquals(CueSounds.SAMPLE_RATE * 400 / 1000, pcm.size)
        assertEquals(440.0, measuredHz(pcm), 6.0)
    }

    @Test
    fun `Toene setzen weich ein, klingen aus und enden bei null - kein Knacken`() {
        for (notes in listOf(
            CueSounds.countIn(LoadChange.UP, 3)!!, CueSounds.stepStart(LoadChange.UP), CueSounds.stepStart(LoadChange.DOWN),
            CueSounds.stepStart(LoadChange.SAME), CueSounds.finished(), CueSounds.limiterEngaged(),
        )) {
            val pcm = CueSounds.render(notes)
            assertTrue(pcm.isNotEmpty())
            assertEquals(0, pcm.first().toInt())
            assertEquals(0, pcm.last().toInt())
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("laut, aber nicht übersteuert: $peak", peak in 28000..31200)
            // Einsatz und Ende ohne Sprung: in der ersten und letzten Millisekunde bleibt der Pegel klein
            val ms = CueSounds.SAMPLE_RATE / 1000
            assertTrue("Einsatz", pcm.take(ms / 4).all { abs(it.toInt()) < 8000 })
            assertTrue("Ende", pcm.takeLast(ms / 4).all { abs(it.toInt()) < 8000 })
            // das letzte Zehntel ist deutlich leiser als das erste
            val tenth = pcm.size / 10
            val head = pcm.take(tenth * 2).maxOf { abs(it.toInt()) }
            val tail = pcm.takeLast(tenth).maxOf { abs(it.toInt()) }
            assertTrue("Ausklang $tail gegen Einsatz $head", tail < head / 2)
        }
    }

    @Test
    fun `ueberlagerte Toene uebersteuern nicht und leeres Signal ist leer`() {
        val loud = List(6) { Note(500.0 + 3 * it, 300) }
        val pcm = CueSounds.render(loud)
        assertTrue(pcm.maxOf { abs(it.toInt()) } <= (0.95 * Short.MAX_VALUE).toInt() + 1)
        assertEquals(0, CueSounds.render(emptyList()).size)
        // der Abschlussklang dauert so lange wie sein letzter Ton
        assertEquals(CueSounds.SAMPLE_RATE * 1440 / 1000, CueSounds.render(CueSounds.finished()).size)
        assertEquals(1440, CueSounds.durationMs(CueSounds.finished()))
    }

    @Test
    fun `Klangfarben passen zur Bedeutung und bleiben unter 4 kHz`() {
        // höchster Teilton: Glocke 4,07 × 880 Hz ≈ 3,6 kHz, Bläser 6 × 523 Hz ≈ 3,1 kHz – nichts Schrilles
        val all = CueSounds.stepStart(LoadChange.UP) + CueSounds.finished() + CueSounds.countIn(LoadChange.UP, 1)!!
        assertTrue(all.all { it.frequencyHz <= 900.0 })
        // die Glocke schlägt dreimal an
        assertEquals(3, CueSounds.stepStart(LoadChange.UP).count { it.timbre == Timbre.BELL })
        assertTrue(CueSounds.stepStart(LoadChange.DOWN).all { it.timbre == Timbre.GONG })
        assertTrue(CueSounds.countIn(LoadChange.UP, 2)!!.all { it.timbre == Timbre.TICK })
    }
}
