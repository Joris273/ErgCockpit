package de.ergcockpit

import de.ergcockpit.core.workout.PlayerStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenOnTest {

    @Test
    fun `Display waehrend der Fahrt immer an, bereit und pausiert begrenzt, ohne Workout nicht (Befund N4)`() {
        assertEquals(Long.MAX_VALUE, screenOnMs(true, PlayerStatus.RUNNING))
        assertEquals(20 * 60_000L, screenOnMs(true, PlayerStatus.READY))
        assertEquals(20 * 60_000L, screenOnMs(true, PlayerStatus.PAUSED))
        assertEquals(20 * 60_000L, screenOnMs(true, PlayerStatus.FINISHED))
        for (s in PlayerStatus.entries) assertEquals(0L, screenOnMs(false, s))
    }
}
