package de.ergcockpit.device

import org.junit.Assert.assertEquals
import org.junit.Test

/** Befund K2: Ein Gurtwechsel darf den Trainer nicht trennen und umgekehrt. */
class RebuildPlanTest {

    private val base = Selection(
        simulator = false, trainerTransport = "BLE", trainerAddress = "AA:BB", trainerName = "KICKR BIKE",
        dirconHost = "", dirconPort = 36866, dirconName = "", heartAddress = "CC:DD", heartName = "H10", ftpW = 0,
    )

    @Test
    fun `erster Aufbau verbindet beide`() {
        assertEquals(RebuildPlan(trainer = true, heart = true), rebuildPlan(null, base))
    }

    @Test
    fun `Gurtwechsel laesst den Trainer stehen`() {
        assertEquals(RebuildPlan(trainer = false, heart = true), rebuildPlan(base, base.copy(heartAddress = "EE:FF", heartName = "H9")))
    }

    @Test
    fun `Trainerwechsel laesst den Gurt stehen`() {
        assertEquals(RebuildPlan(trainer = true, heart = false), rebuildPlan(base, base.copy(trainerAddress = "11:22")))
        assertEquals(RebuildPlan(trainer = true, heart = false), rebuildPlan(base, base.copy(trainerTransport = "DIRCON", dirconHost = "kickr.local")))
    }

    @Test
    fun `Simulator an oder aus und FTP im Simulator bauen beide neu, Geraetefelder im Simulator nichts`() {
        val sim = base.copy(simulator = true, ftpW = 250)
        assertEquals(RebuildPlan(trainer = true, heart = true), rebuildPlan(base, sim))
        assertEquals(RebuildPlan(trainer = true, heart = true), rebuildPlan(sim, base))
        assertEquals(RebuildPlan(trainer = true, heart = true), rebuildPlan(sim, sim.copy(ftpW = 260)))
        assertEquals(RebuildPlan(trainer = false, heart = false), rebuildPlan(sim, sim.copy(heartAddress = "EE:FF")))
    }
}
