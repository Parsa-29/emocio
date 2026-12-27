package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class TerminalRecoveryTest {
    @Test fun onlyUnexpectedLossOfReadyTerminalConsumesBudget() {
        val recovery = TerminalRecovery()
        for (phase in LocalPhase.entries) {
            if (phase != LocalPhase.FAILED)
                assertNull(recovery.nextDelay(true, true, false, phase))
        }
        assertNull(recovery.nextDelay(false, true, false, LocalPhase.FAILED))
        assertNull(recovery.nextDelay(true, false, false, LocalPhase.FAILED))
        assertNull(recovery.nextDelay(true, true, true, LocalPhase.FAILED))
        assertEquals(3000L, recovery.nextDelay(true, true, false, LocalPhase.FAILED))
    }

    @Test fun repeatedReadyDoesNotResetBudgetUntilManualStart() {
        fun TerminalRecovery.crash() = nextDelay(true, true, false, LocalPhase.FAILED)
        val recovery = TerminalRecovery()
        assertEquals(3000L, recovery.crash())
        assertEquals(10000L, recovery.crash())
        repeat(5) { assertNull(recovery.crash()) }
        assertEquals(3000L, TerminalRecovery().crash())
    }
}
