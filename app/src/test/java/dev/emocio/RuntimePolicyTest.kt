package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class RuntimePolicyTest {
    @Test fun stopBeforeReadyWaitsForSerialAndNeverSendsTwice() {
        var stops = 0
        val gate = ShutdownGate { stops++ }
        gate.stop()
        assertTrue(gate.cancelled)
        assertEquals(0, stops)
        gate.ready()
        gate.stop()
        assertEquals(1, stops)
        assertFalse(gate.cleanExit(false))
        assertTrue(gate.cleanExit(true))
    }

    @Test fun stopAfterReadyIsImmediateAndRequiresGuestAcknowledgement() {
        var stops = 0
        val gate = ShutdownGate { stops++ }
        gate.ready()
        assertFalse(gate.cleanExit(true))
        gate.stop()
        assertEquals(1, stops)
        assertFalse(gate.cleanExit(false))
        assertTrue(gate.cleanExit(true))
    }

    @Test fun sessionEndsOnlyAfterTerminalState() {
        for (phase in LocalPhase.entries) {
            val state = LocalState(phase)
            val terminal = phase in setOf(LocalPhase.IDLE, LocalPhase.NO_SPACE, LocalPhase.FAILED, LocalPhase.STOPPED)
            assertEquals(!terminal, state.serviceActive)
            assertEquals(!terminal, state.needsCpu)
        }
    }

    @Test fun noIdleWakeLockOrCredentialInNotificationState() {
        val idle = LocalState(LocalPhase.READY, agent = AgentState(AgentPhase.SIGNED_IN))
        assertTrue(idle.serviceActive)
        assertFalse(idle.needsCpu)
        assertTrue(idle.copy(project = ProjectState(op = "run")).needsCpu)
        assertTrue(idle.copy(agent = AgentState(AgentPhase.RUNNING)).needsCpu)
        val login = idle.copy(agent = AgentState(AgentPhase.CODE, code = "PRIVATE"))
        assertTrue(login.needsCpu)
        assertFalse(login.serviceStatus.name.contains("PRIVATE"))
        assertFalse(idle.copy(project = ProjectState(changes = 1)).needsCpu)
        assertFalse(idle.copy(agent = AgentState(AgentPhase.OFFLINE)).needsCpu)
    }
}
