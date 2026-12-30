package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class FirstRunTest {
    private fun step(state: LocalState, installed: Boolean = false, enrolled: Boolean = false,
                     readiness: SetupReadiness? = SetupReadiness.READY) =
        FirstRun.next(state, installed, enrolled, readiness)

    @Test fun doesNotSkipChecksOrAskForTheSameInviteTwice() {
        val idle = LocalState(LocalPhase.IDLE)
        assertEquals(FirstRun.CHECK, step(idle, readiness = SetupReadiness.MEMORY))
        assertEquals(FirstRun.INVITE, step(idle))
        assertEquals(FirstRun.INSTALL, step(idle, enrolled = true, readiness = SetupReadiness.RESUME))
        assertNull(step(idle, installed = true))
        assertEquals(FirstRun.INSTALL, step(LocalState(LocalPhase.BOOTING, terminal = true)))
        assertNull(step(LocalState(LocalPhase.FAILED, terminal = true)))
    }

    @Test fun distinguishesUnknownMissingAndLocalCredentialsWithoutClaimingLogin() {
        val ready = LocalState(LocalPhase.READY, terminal = true)
        assertEquals(FirstRun.DETECT, step(ready))
        assertEquals(FirstRun.REPAIR, step(ready.copy(dashboard = AgentDashboard.parse("AC AGENTS 000 000"))))
        assertEquals(FirstRun.CONNECT, step(ready.copy(dashboard = AgentDashboard.parse("AC AGENTS 100 100"))))
        assertEquals(FirstRun.WORK, step(ready.copy(dashboard = AgentDashboard.parse("AC AGENTS 100 110"))))
        assertNull(step(ready.copy(webEnabled = true)))
        assertNull(step(ready.copy(alwaysOn = true)))
        assertNull(step(ready.copy(terminal = false)))
    }
}
