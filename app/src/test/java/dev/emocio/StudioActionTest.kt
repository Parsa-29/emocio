package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class StudioActionTest {
    @Test fun pilotToolsAreBoundToKnownProvidersAndCommands() {
        val actions = StudioAction.entries.associateBy { it.name }
        for (cmd in listOf("HEALTH", "DEV", "OVERVIEW", "VERIFY", "COMPATIBILITY", "SUPERVISE", "RECONNECT")) {
            val action = requireNotNull(actions[cmd]) { cmd }
            assertNull(action.command("claude;id"))
            if (cmd == "SUPERVISE" || cmd == "RECONNECT") {
                assertEquals("emocio " + cmd.lowercase() + " codex", action.command("codex"))
                assertNull(action.command())
            }
        }
        assertEquals("emocio supervise claude", actions["SUPERVISE"]!!.command("claude"))
        assertNull(actions["RECONNECT"]!!.command("claude"))
        assertEquals("emocio dev verify", actions["VERIFY"]!!.command())
        assertEquals("emocio harness compatibility /run/incoming", actions["COMPATIBILITY"]!!.command())
    }

    @Test fun manualPairingIsOnlyForCodex() {
        assertEquals("emocio pair codex", StudioAction.PAIR.command("codex"))
        assertEquals("emocio unpair codex", StudioAction.UNPAIR.command("codex"))
        assertNull(StudioAction.PAIR.command("claude"))
        assertNull(StudioAction.UNPAIR.command("codex; echo"))
    }

    @Test fun fixedCommandsRefuseExtraArguments() {
        for (action in listOf(StudioAction.LIST, StudioAction.WHERE, StudioAction.PLAN,
            StudioAction.DIFF, StudioAction.SPACE, StudioAction.TOOLS)) {
            assertEquals("emocio " + action.name.lowercase(), action.command())
            assertNull(action.command("x"))
        }
        assertEquals("setup-claude", StudioAction.SETUP.command())
        assertNull(StudioAction.SETUP.command("--help"))
        for (action in listOf(StudioAction.LOGIN, StudioAction.LOGOUT, StudioAction.STATUS, StudioAction.RUN, StudioAction.REMOTE)) {
            assertEquals("emocio " + action.name.lowercase() + " codex", action.command("codex"))
            assertEquals("emocio " + action.name.lowercase() + " claude", action.command("claude"))
            assertNull(action.command())
            assertNull(action.command("claude;echo"))
        }
    }

    @Test fun namesAndRepositoryComponentsAreBoundedSingleShellWords() {
        val bad = listOf("", "a".repeat(65), "-v", "..", ".hidden", "x y", "x;y", "x\ny", "x\r", "x\t",
            "x\u0000", "x\u202e", "x|y", "x&y", "x*", "x`id`", "x$(id)", "x'", "x\\y", "x/y", "é")
        for (action in listOf(StudioAction.NEW, StudioAction.USE, StudioAction.WORKTREE, StudioAction.RECEIVE)) {
            for (name in bad) assertNull(action.command(name))
            for (name in listOf("_", "9", "Name_0.1-rc", "a".repeat(64))) {
                assertEquals("emocio " + action.name.lowercase() + " " + name, action.command(name))
            }
        }
        assertEquals("emocio clone _org/repo.1", StudioAction.CLONE.command("_org/repo.1"))
        assertNull(StudioAction.CLONE.command("repo"))
        for (name in bad) {
            assertNull(StudioAction.CLONE.command("$name/repo"))
            assertNull(StudioAction.CLONE.command("org/$name"))
        }
    }
}
