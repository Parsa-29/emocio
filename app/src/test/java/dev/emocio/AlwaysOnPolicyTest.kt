package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class AlwaysOnPolicyTest {
    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()

    @Test fun unattendedManagedStartCannotBeAnInstallationOrEnrollment() {
        val dir = folder.newFolder()
        val runtime = dir.resolve("runtime").apply { mkdir() }
        fun ready(setup: Boolean = false) = managedRuntimeReady(dir, setup)
        assertFalse(ready())
        runtime.resolve("active").writeText("catalog")
        runtime.resolve("terminal.ext4").writeBytes(byteArrayOf(1))
        assertFalse(ready())
        dir.resolve("device-enrolled-v1").createNewFile()
        assertTrue(ready())
        assertFalse(ready(true))
        runtime.resolve("agents-ready-v1").createNewFile()
        assertTrue(ready(true))
        runtime.resolve("terminal.ext4").delete()
        assertFalse(ready(true))
    }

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
