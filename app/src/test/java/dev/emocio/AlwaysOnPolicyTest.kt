package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class AlwaysOnPolicyTest {
    @Test fun offlineWaitsAndRecoveryHasOneAttemptAtATime() {
        val policy = AlwaysOnPolicy()
        assertFalse(policy.begin())
        policy.network(true)
        assertTrue(policy.begin())
        assertFalse(policy.begin())
        policy.network(false)
        assertFalse(policy.begin())
        policy.network(true)
        assertTrue(policy.begin())
        policy.cancel()
        policy.network(true)
        assertFalse(policy.begin())
        assertNull(policy.ended(BrowserStatus.FAILED))
    }

    @Test fun boundedBackoffAndNeverRetryManualStop() {
        val policy = AlwaysOnPolicy()
        policy.network(true)
        for (seconds in listOf(1, 2, 4, 8, 16, 30, 30)) {
            assertTrue(policy.begin())
            assertEquals(seconds * 1000L, policy.ended(BrowserStatus.FAILED))
        }
        assertTrue(policy.begin())
        policy.ready()
        assertEquals(1000L, policy.ended(BrowserStatus.EXPIRED))
        assertTrue(policy.begin())
        assertNull(policy.ended(BrowserStatus.OFF))
        assertFalse(policy.begin())
    }
}
