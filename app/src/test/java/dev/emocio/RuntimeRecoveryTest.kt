package dev.emocio

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val checkpoint get() = RuntimeCheckpoint(folder.root)
    private val disk = TerminalDisk(1, 22, 2147483648L)

    @Test fun onlyAnInterruptedInstallCanRecoverWithoutAnExistingDisk() {
        checkpoint.arm(RecoveryMode.INSTALL, 3, 50L, null)
        assertEquals(RecoveryMode.INSTALL, checkpoint.take(3, 51, null, RestartSetup.INSTALL, false))
        assertNull(checkpoint.take(3, 52, null, RestartSetup.INSTALL, false))
        checkpoint.arm(RecoveryMode.UPDATE, 3, 50L, disk)
        assertNull(checkpoint.take(3, 51, null, RestartSetup.UPDATE, true))
        checkpoint.arm(RecoveryMode.UPDATE, 3, 50L, disk)
        assertEquals(RecoveryMode.UPDATE, checkpoint.take(3, 51, disk, RestartSetup.UPDATE, true))
    }

    @Test fun sameBootAndSameDiskAreRequiredAndStopDisarmsRecovery() {
        fun arm() = checkpoint.arm(RecoveryMode.TERMINAL, 3, 50, disk)
        arm()
        assertNull(checkpoint.take(3, 51, disk.copy(inode = 23), null, true))
        arm()
        assertNull(checkpoint.take(4, 51, disk, null, true))
        arm()
        assertNull(checkpoint.take(3, 49, disk, null, true))
        arm()
        assertNull(checkpoint.take(3, 2 * 24 * 3600_000L, disk, null, true))
        arm()
        checkpoint.clear()
        assertNull(checkpoint.take(3, 51, disk, null, true))
        arm()
        assertEquals(RecoveryMode.TERMINAL, checkpoint.take(3, 51, disk, null, true))
        assertNull(checkpoint.take(3, 51, disk, null, true))
    }

    @Test fun stopWinsOverLateReadyAndCanRetireARecordFromThePreviousProcess() {
        val session = checkpoint
        session.arm(RecoveryMode.INSTALL, 3, 50, null)
        session.clear()
        // A late guest READY from the same session must not re-arm the marker.
        session.arm(RecoveryMode.TERMINAL, 3, 52, disk)
        assertNull(checkpoint.take(3, 53, disk, null, true))
        assertFalse(folder.root.resolve("resume-v1.new").exists())
        checkpoint.arm(RecoveryMode.TERMINAL, 3, 54, disk)
        checkpoint.clear()
        assertNull(checkpoint.take(3, 55, disk, null, true))
    }

    @Test fun mismatchedSetupAndMalformedRecordsNeverStartAnything() {
        checkpoint.arm(RecoveryMode.INSTALL, 3, 50, null)
        assertNull(checkpoint.take(3, 51, null, RestartSetup.UPDATE, false))
        checkpoint.arm(RecoveryMode.UPDATE, 3, 50, disk)
        assertNull(checkpoint.take(3, 51, disk, RestartSetup.UPDATE, false))
        folder.root.resolve("resume-v1").writeText("TERMINAL 3 50 1 22 2147483648 echo pwned")
        assertNull(checkpoint.take(3, 51, disk, null, true))
    }

    @Test fun pressureReducesTheGuestProfileAndNeverUpsizesAConstrainedPhone() {
        val high = GuestLimits(1536, 2)
        val low = GuestLimits(1024, 1)
        val normal = Reading(0, 280, 70, false, 0, 3000, null, null)
        fun profile(row: Reading, free: Long = 2048L, base: GuestLimits = high) =
            RuntimeResources.profile(base, row, free * 1048576L)
        assertEquals(high, profile(normal))
        assertEquals(low, profile(normal.copy(thermal = 3)))
        assertEquals(low, profile(normal.copy(temperature = 440)))
        assertEquals(low, profile(normal.copy(level = 12)))
        assertEquals(high, profile(normal.copy(level = 12, charging = true)))
        assertEquals(low, profile(normal, free = 320))
        assertEquals(low, profile(normal.copy(availableMiB = 1650)))
        assertEquals(low, profile(normal, base = low))
    }
}
