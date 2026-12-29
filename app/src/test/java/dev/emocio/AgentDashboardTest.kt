package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class AgentDashboardTest {
    @Test fun acceptsOnlyFixedMetadataAndDistinguishesDaemonFromConnection() {
        val result = checkNotNull(AgentDashboard.parse("AC AGENTS 112 101"))
        assertEquals(RemoteHint.REQUESTED, checkNotNull(result.codex).remote)
        assertEquals(RemoteHint.ACTIVE, checkNotNull(result.claude).remote)
        assertTrue(checkNotNull(result.codex).credentials)
        assertFalse(checkNotNull(result.claude).credentials)
        assertEquals(false, AgentDashboard.parse("AC AGENTS 100 000")?.claude?.installed)
        for (bad in listOf("AC AGENTS 100 112", "AC AGENTS 111 100 secret", "AC AGENTS 911 011", "AC READY"))
            assertNull(AgentDashboard.parse(bad))
    }
}
