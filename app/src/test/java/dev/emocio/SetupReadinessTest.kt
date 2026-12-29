package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

internal fun setupReport(): DeviceReport {
    val target = RuntimeTarget(false, true, false, 34, "arm64-v8a", 4096, true,
        production = true, selfService = true)
    val free = 2700L * 1048576
    return DeviceReport(false, "14", target.abi, null, free, null, target, 1536L * 1048576,
        2, GuestLimits(1024, 1), null, null, null, false, StoragePlan(free, free, 0), null)
}

class SetupReadinessTest {
    @get:Rule val temp = TemporaryFolder()
    private val report = setupReport()

    @Test fun stagedDownloadsDeferSpaceToInstallerButStillCheckPlatformAndMemory() {
        val root = temp.root
        val guest = temp.newFolder("guest-42")
        val downloads = temp.newFolder("downloads")
        assertFalse(SetupReadiness.hasStagedInstall(root))
        val partial = downloads.resolve("a".repeat(64) + ".part").apply { writeText("partial") }
        assertTrue(SetupReadiness.hasStagedInstall(root))
        partial.delete()
        guest.resolve("Image").writeText("verified")
        assertTrue(SetupReadiness.hasStagedInstall(root))
        val staged = report.copy(free = 512L * 1048576, stagedInstall = true)
        assertTrue(SetupReadiness.check(staged).ready)
        assertFalse(SetupReadiness.check(staged.copy(limits = null)).ready)
        assertFalse(SetupReadiness.check(staged.copy(target = staged.target.copy(sdk = 33))).ready)
    }

    @Test fun eligibilityUsesTheSamePlatformRulesAsRuntime() {
        val phone = report.target
        for (target in listOf(phone, phone.copy(sdk = 36, pageBytes = 16384),
            phone.copy(sdk = 36, virtual = true))) {
            assertTrue(SetupReadiness.check(report.copy(target = target, virtual = target.virtual)).ready)
        }
        for (target in listOf(phone.copy(production = false), phone.copy(sdk = 33), phone.copy(sdk = 37),
            phone.copy(abi = "x86_64"), phone.copy(pageBytes = 8192), phone.copy(payload = false))) {
            assertFalse(SetupReadiness.check(report.copy(target = target)).ready)
        }
    }

    @Test fun knownAndAvailableResourcesAreRequiredEvenWithLowMemorySignals() {
        assertEquals(SetupReadiness.MEMORY, SetupReadiness.check(report.copy(limits = null)))
        assertEquals(SetupReadiness.MEMORY, SetupReadiness.check(report.copy(available = 1536L * 1048576 - 1)))
        assertEquals(SetupReadiness.UNKNOWN, SetupReadiness.check(report.copy(available = null)))
        assertEquals(SetupReadiness.UNKNOWN, SetupReadiness.check(report.copy(free = null)))
        assertEquals(SetupReadiness.UNKNOWN, SetupReadiness.check(report.copy(terminalStorage = null)))
        assertEquals(SetupReadiness.SPACE, SetupReadiness.check(report.copy(free = report.free!! - 1)))
        assertTrue(SetupReadiness.check(report.copy(free = 500, terminalStorage = StoragePlan(1000, 500, 0))).ready)
    }
}
