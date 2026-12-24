package de.ergcockpit.device

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Trainer und Gurt werden frei, wenn die App ohne Fahrt im Hintergrund liegt – und nur dann. */
@OptIn(ExperimentalCoroutinesApi::class)
class IdleReleaseTest {

    private var released = 0

    private fun TestScope.idle() = IdleRelease(backgroundScope, AFTER_MS) { released++ }

    @Test
    fun `nach der Frist im Hintergrund einmal freigeben`() = runTest {
        idle().hidden { false }
        advanceTimeBy(AFTER_MS)
        assertEquals("erst nach Ablauf", 0, released)
        advanceTimeBy(1)
        assertEquals(1, released)
        advanceTimeBy(10 * AFTER_MS)
        assertEquals(1, released)
    }

    @Test
    fun `kurz in eine andere App und zurueck trennt nichts`() = runTest {
        val idle = idle()
        repeat(5) {
            idle.hidden { false }
            advanceTimeBy(AFTER_MS - 1)
            idle.visible()
            advanceTimeBy(AFTER_MS)
        }
        assertEquals(0, released)
    }

    @Test
    fun `waehrend der Fahrt bleibt alles verbunden, danach wird freigegeben`() = runTest {
        var recording = true
        idle().hidden { recording }
        advanceTimeBy(20 * AFTER_MS)
        assertEquals(0, released)
        recording = false
        advanceTimeBy(AFTER_MS + 1)
        assertEquals(1, released)
    }

    @Test
    fun `mehrfaches Ausblenden startet die Frist neu statt sie zu verdoppeln`() = runTest {
        val idle = idle()
        idle.hidden { false }
        advanceTimeBy(AFTER_MS / 2)
        idle.hidden { false }
        advanceTimeBy(AFTER_MS / 2 + 1)
        assertEquals(0, released)
        advanceTimeBy(AFTER_MS)
        assertEquals(1, released)
    }

    private companion object {
        const val AFTER_MS = 60_000L
    }
}
