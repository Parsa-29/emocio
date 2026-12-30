package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class ControlCenterTest {
    private val ready = LocalState(LocalPhase.READY, terminal = true,
        dashboard = AgentDashboard.parse("AC AGENTS 110 000"))
    private val idle = LocalState(LocalPhase.IDLE)

    @Test fun previewOnlyAllowsActionsForTheSelectedLocalAgent() {
        assertEquals("emocio remote codex", ControlCenter.command(ready, "codex", StudioAction.REMOTE))
        assertEquals("setup-claude", ControlCenter.command(ready, "claude", StudioAction.SETUP))
        assertNull(ControlCenter.command(ready, "claude", StudioAction.RUN))
        assertNull(ControlCenter.command(ready, "codex", StudioAction.SETUP))
        assertNull(ControlCenter.command(ready, "codex;echo", StudioAction.STATUS))
        assertNull(ControlCenter.command(ready, "codex", StudioAction.NEW))
        for (blocked in listOf(idle, ready.copy(webEnabled = true), ready.copy(alwaysOn = true),
                ready.copy(terminal = false), ready.copy(dashboard = null))) {
            assertNull(ControlCenter.command(blocked, "codex", StudioAction.RUN))
        }
    }

    @Test fun sharedTerminalBusyBlocksEitherAgentAndDaemonCanStopAfterLogout() {
        val busy = ready.copy(dashboard = AgentDashboard.parse("AC AGENTS 111 110"))
        for (action in StudioAction.entries) for (name in listOf("codex", "claude"))
            assertNull(ControlCenter.command(busy, name, action))
        val daemon = ready.copy(dashboard = AgentDashboard.parse("AC AGENTS 102 100"))
        assertEquals("emocio unpair codex", ControlCenter.command(daemon, "codex", StudioAction.UNPAIR))
    }

    @Test fun updatesKeepCodexInTheSignedCatalogAndRequireLocalClaude() {
        assertFalse(ControlCenter.canUpdateLinux(ready, true, true))
        assertFalse(ControlCenter.canUpdateLinux(idle, false, true))
        assertTrue(ControlCenter.canUpdateLinux(idle, true, true))
        val both = ready.copy(dashboard = AgentDashboard.parse("AC AGENTS 100 100"))
        assertEquals("apk add --no-cache --upgrade claude-code && claude --version",
            ControlCenter.command(both, "claude", StudioAction.UPGRADE_CLAUDE))
        assertNull(ControlCenter.command(both, "codex", StudioAction.UPGRADE_CLAUDE))
        assertNull(ControlCenter.command(ready, "claude", StudioAction.UPGRADE_CLAUDE))
        assertNull(ControlCenter.command(both.copy(dashboard = AgentDashboard.parse("AC AGENTS 100 111")),
            "claude", StudioAction.UPGRADE_CLAUDE))
    }

    @Test fun prioritizeSafetyBeforeRetryAndNeverReplayAnAgent() {
        val healthy = setupReport().copy(notifications = true)
        assertEquals(Repair.NOTIFICATIONS, ControlCenter.repair(setupReport(), idle, false))
        assertEquals(Repair.SPACE, ControlCenter.repair(healthy.copy(free = 20), idle, true))
        assertEquals(Repair.COOL, ControlCenter.repair(healthy.copy(thermal = 4), ready, true))
        val failed = LocalState(LocalPhase.FAILED, terminal = true, detail = "download")
        assertEquals(Repair.RETRY, ControlCenter.repair(healthy, failed, false))
        assertEquals(Repair.REVIEW, ControlCenter.repair(healthy, failed.copy(detail = "access"), false))
        assertEquals(Repair.REVIEW, ControlCenter.repair(healthy, failed.copy(terminal = false), false))
        assertEquals(Repair.NETWORK, ControlCenter.repair(healthy, ready.copy(waitingNetwork = true), true))
        assertEquals(Repair.CLEAR, ControlCenter.repair(healthy, idle, false))
    }
}
