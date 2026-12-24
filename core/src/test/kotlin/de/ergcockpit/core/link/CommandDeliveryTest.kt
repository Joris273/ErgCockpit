package de.ergcockpit.core.link

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kommandos kommen an, auch wenn der Trainer einmal nicht antwortet, und Veraltetes geht nie nach Neuem hinaus. */
@OptIn(ExperimentalCoroutinesApi::class)
class CommandDeliveryTest {

    private val slope = TrainerCommand.Slope(3.5)

    /** Trainer, der die ersten [refuse] Kommandos nicht bestätigt und je [tookMs] braucht. */
    private class Fixture(scope: TestScope, var refuse: Int = 0, tookMs: Long = 0, trainerThere: Boolean = true) {
        val sent = ArrayList<Pair<Long, String>>()
        val done = ArrayList<Pair<String, Boolean?>>()
        val delivery = CommandDelivery(
            send = { command ->
                sent += scope.testScheduler.currentTime to command.text
                delay(tookMs)
                if (!trainerThere) null else refuse-- <= 0
            },
            onDone = { command, ok -> done += command.text to ok },
        )

        init {
            scope.backgroundScope.launch { delivery.run() }
            scope.runCurrent()
        }

        val texts get() = sent.map { it.second }
    }

    @Test
    fun `Moduswechsel in die freie Fahrt wird wiederholt, bis der Trainer ihn bestaetigt`() = runTest {
        val f = Fixture(this, refuse = 2)
        f.delivery.offer(slope)
        advanceTimeBy(2_000)
        assertEquals(listOf(0L, 300L, 600L), f.sent.map { it.first })
        assertEquals(listOf("STEIGUNG 3.5 %" to true), f.done)
    }

    @Test
    fun `nach vier schnellen Versuchen gilt sie als nicht bestaetigt, bis zur Auffrischung folgt jede Sekunde ein weiterer`() = runTest {
        val f = Fixture(this, refuse = 99)
        f.delivery.offer(slope)
        advanceTimeBy(1_000)
        assertEquals(listOf(0L, 300L, 600L, 900L), f.sent.map { it.first })
        assertEquals(listOf("STEIGUNG 3.5 %" to false), f.done)

        advanceTimeBy(30_000)
        assertEquals(CommandDelivery.MAX_ATTEMPTS, f.sent.size)
        assertEquals("die Auffrischung kommt nach 10 s", 9_900L, f.sent.last().first)
    }

    @Test
    fun `nimmt der Trainer die Steigung spaeter doch an, erlischt die Warnung`() = runTest {
        val f = Fixture(this, refuse = 5)
        f.delivery.offer(slope)
        advanceTimeBy(30_000)
        assertEquals(6, f.sent.size)
        assertEquals(listOf(false, true), f.done.map { it.second })
    }

    @Test
    fun `zurueck in den ERG-Modus wird wiederholt, eine Auffrischung im ERG-Modus nicht`() = runTest {
        val f = Fixture(this)
        f.delivery.offer(slope)
        runCurrent()
        f.refuse = 1
        f.delivery.offer(TrainerCommand.Erg(100))
        advanceTimeBy(1_000)
        assertEquals(listOf("STEIGUNG 3.5 %", "ERG 100", "ERG 100"), f.texts)

        f.refuse = 1
        f.delivery.offer(TrainerCommand.Erg(105))
        advanceTimeBy(1_000)
        assertEquals("im ERG-Modus frischt die Engine auf", listOf("ERG 105"), f.texts.drop(3))
        assertEquals(false, f.done.last().second)
    }

    @Test
    fun `ein neueres Kommando loest die Wiederholung ab`() = runTest {
        val f = Fixture(this, refuse = 99)
        f.delivery.offer(slope)
        runCurrent()
        f.delivery.offer(TrainerCommand.Slope(4.5))
        f.delivery.offer(TrainerCommand.FreeRide)
        advanceTimeBy(5_000)
        assertEquals("nur das neueste geht noch hinaus", listOf("STEIGUNG 3.5 %", "FREI"), f.texts)
    }

    @Test
    fun `kommt das neuere waehrend des Versuchs, geht es ohne Wartezeit hinaus`() = runTest {
        val f = Fixture(this, refuse = 1, tookMs = 2_500)
        f.delivery.offer(slope)
        advanceTimeBy(1_000)
        f.delivery.offer(TrainerCommand.FreeRide)
        advanceTimeBy(1_600)
        assertEquals(listOf(0L to "STEIGUNG 3.5 %", 2_500L to "FREI"), f.sent)
    }

    @Test
    fun `ohne Trainer gibt es nichts zu wiederholen`() = runTest {
        val f = Fixture(this, trainerThere = false)
        f.delivery.offer(slope)
        advanceTimeBy(5_000)
        assertEquals(1, f.sent.size)
        assertTrue(f.done.single().second == null)
    }
}
