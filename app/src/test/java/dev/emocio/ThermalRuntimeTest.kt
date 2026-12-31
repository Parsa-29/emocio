package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class ThermalRuntimeTest {
    @Test fun idleTerminalDoesNotInheritTheNonTerminalAccountProbe() {
        val ready = LocalState(LocalPhase.READY, terminal = true)
        assertFalse(ready.needsCpu)
        assertFalse(ready.copy(webEnabled = true, alwaysOn = true).needsCpu)
        assertTrue(ready.copy(terminalBusy = true).needsCpu)
        assertTrue(ready.copy(phase = LocalPhase.STOPPING).needsCpu)
    }

    @Test fun liveControllerFailsClosedWhenOldGuestCannotThrottle() {
        val budget = GuestBudget()
        assertEquals("POWER 0", budget.request(0, 0))
        assertFalse(budget.expired(40_000))
        assertEquals("POWER 1", budget.request(1, 50_000))
        assertNull(budget.request(1, 51_000))
        budget.reply("EMOCIO_POWER 1")
        assertFalse(budget.expired(80_000))
        assertEquals("POWER 2", budget.request(2, 100_000))
        budget.reply("EMOCIO_POWER 1")
        assertTrue(budget.expired(120_000))
        budget.reply("EMOCIO_POWER 2")
        assertFalse(budget.expired(120_001))
        assertEquals("POWER 0", budget.request(0, 121_000))
        assertEquals("POWER 1", budget.request(1, 122_000))
        budget.reply("EMOCIO_POWER unavailable")
        assertTrue(budget.expired(122_001))
    }

    @Test fun protectionTravelsWithoutChangingLegacyRows() {
        val row = Reading(1, null, null, null, null, null, null, null)
        assertTrue(row.serverStatus(1, 1, 2).decodeToString().contains("\"protection\":2"))
        assertFalse(row.serverStatus(1, 1).decodeToString().contains("protection"))
    }
}
