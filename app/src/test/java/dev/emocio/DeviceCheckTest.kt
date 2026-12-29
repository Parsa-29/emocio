package dev.emocio

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val phone = RuntimeTarget(true, true, false, 36, "arm64-v8a", 16384, true)

    @Test fun pilotAndEmulatorNeverOverlap() {
        assertNull(phone.blocker())
        assertNull(phone.copy(sdk = 34, pageBytes = 4096).blocker())
        assertNotNull(phone.copy(sdk = 33).blocker())
        assertNotNull(phone.copy(sdk = 37).blocker())
        assertNotNull(phone.copy(abi = "x86_64").blocker())
        assertNotNull(phone.copy(debug = false).blocker())
        assertNotNull(phone.copy(pageBytes = 8192).blocker())
        assertNotNull(phone.copy(payload = false).blocker())
        assertNotNull(phone.copy(virtual = true).blocker())
        assertNotNull(phone.copy(pilot = false).blocker())
        val lab = phone.copy(pilot = false, virtual = true)
        assertNull(lab.blocker())
        assertNotNull(lab.copy(sdk = 35).blocker())
    }

    @Test fun onlyTheProductionSelfServicePhoneBuildAlsoRunsOnArm64Api36Avd() {
        val beta = phone.copy(debug = false, production = true, virtual = true, selfService = true)
        assertNull(beta.blocker())
        assertNull(beta.copy(pageBytes = 4096).blocker())
        assertNull(beta.copy(virtual = false, sdk = 34).blocker())
        assertNotNull(beta.copy(debug = true).blocker())
        assertNotNull(beta.copy(production = false).blocker())
        assertNotNull(beta.copy(selfService = false).blocker())
        assertEquals(RuntimeBlock.SDK, beta.copy(sdk = 35).blocker())
        assertEquals(RuntimeBlock.SDK, beta.copy(sdk = 37).blocker())
        assertEquals(RuntimeBlock.ABI, beta.copy(abi = "x86_64").blocker())
        assertEquals(RuntimeBlock.PAGES, beta.copy(pageBytes = 8192).blocker())
        assertEquals(RuntimeBlock.FILES, beta.copy(payload = false).blocker())
    }

    @Test fun leaveHeadroomAndNeverOvercommit() {
        fun choose(mib: Int, cores: Int, low: Boolean = false) =
            GuestLimits.choose(mib * 1048576L, cores, low)
        assertNull(choose(1535, 8))
        assertNull(choose(4096, 0))
        assertNull(choose(4096, 8, low = true))
        assertEquals(GuestLimits(1024, 1), choose(1536, 2))
        assertEquals(GuestLimits(1536, 2), choose(2048, 8))
    }

    @Test fun rejectForgedMetricsAndUnexpectedGuestSizing() {
        val limits = GuestLimits(1536, 2)
        val parsed = GuestSample.parse("AC METRICS 1499000 2 14 3 9", limits)
        assertEquals(14, parsed.gitMs)
        for (bad in listOf("1499000 4 14 3 9", "0 2 14 3 9", "1499000 2 -1 3 9", "1499000 2 14 3 9 x")) {
            assertThrows(IllegalStateException::class.java) { GuestSample.parse("AC METRICS $bad", limits) }
        }
    }

    @Test fun countFreshMissingAndReplacementBytesWithoutTouchingUserDisk() {
        val digest = "a".repeat(64)
        val spec = listOf("Image", "initrd", "linux.ext4", "terminal.ext4")
            .joinToString("\n") { "$it 4 $digest" }
        val files = RuntimeFiles(tmp.root) { Long.MAX_VALUE }
        val reserve = 192L * 1024 * 1024
        assertEquals(StoragePlan(reserve + 16, reserve + 16, 0), files.estimate(spec))
        val disk = File(tmp.root, "terminal.ext4").apply { writeText("user") }
        File(tmp.root, "linux.ext4").writeText("data")
        File(tmp.root, "installed").writeText(spec.replace("linux.ext4 4 $digest", "linux.ext4 4 " + "b".repeat(64)))
        assertEquals(StoragePlan(reserve + 16, reserve + 12, 4), files.estimate(spec))
        assertEquals("user", disk.readText())
    }
}
