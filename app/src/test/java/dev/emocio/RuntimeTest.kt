package dev.emocio

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val events = listOf(
        "AC LINUX aarch64 6.12.123-0-virt", "AC GIT " + "a".repeat(40),
        "AC DOCKER 28.3.3", "AC CODEX codex-cli 0.180.0", "AC READY"
    )

    @Test fun requiresActualOrderedGuestEvidence() {
        val probe = GuestEvents()
        assertNull(probe.accept("LAB END"))
        assertNull(probe.accept("diagnostic AC READY"))
        assertEquals(
            listOf(LocalPhase.GIT, LocalPhase.DOCKER, LocalPhase.CODEX, null, LocalPhase.READY),
            events.map(probe::accept)
        )
        assertNull(probe.accept("AC ALIVE"))
        assertThrows(IllegalStateException::class.java) { probe.accept("AC FAILED session") }
    }

    @Test fun noStaleReadyOrPartialSuccess() {
        for (skip in 0..3) {
            val probe = GuestEvents()
            assertThrows(IllegalStateException::class.java) {
                events.filterIndexed { i, _ -> i != skip }.forEach { probe.accept(it) }
            }
        }
        assertThrows(IllegalStateException::class.java) { GuestEvents().accept("AC ALIVE") }
        assertThrows(IllegalStateException::class.java) { GuestEvents().accept("AC LINUX x86_64 6.12.123-0-virt") }
    }

    private val sample = "test guest".toByteArray()
    private fun pack(data: ByteArray) = ByteArrayOutputStream().apply {
        GZIPOutputStream(this).use { it.write(data) }
    }.toByteArray().inputStream()
    private val digest = MessageDigest.getInstance("SHA-256").digest(sample).joinToString("") { "%02x".format(it) }
    private val spec = listOf("Image", "initrd", "linux.ext4").joinToString("\n") { "$it ${sample.size} $digest" }
    private val withWorkspace = "$spec\nworkspace.ext4 ${sample.size} $digest"

    @Test fun workspaceIsSeededOnceAndSurvivesBaseRepair() {
        val files = RuntimeFiles(tmp.root) { Long.MAX_VALUE }
        val disk = File(tmp.root, "workspace.ext4")
        files.install(spec, { pack(sample) }) {}
        files.install(withWorkspace, { name ->
            assertEquals("workspace.ext4.acimg", name)
            pack(sample)
        }) {}
        assertArrayEquals(sample, disk.readBytes())
        val changed = sample.reversedArray()
        disk.writeBytes(changed)
        File(tmp.root, "linux.ext4").writeBytes(changed)
        files.install(withWorkspace, { name ->
            assertEquals("linux.ext4.acimg", name)
            pack(sample)
        }) {}
        assertArrayEquals(changed, disk.readBytes())
        assertArrayEquals(sample, File(tmp.root, "linux.ext4").readBytes())
    }

    @Test fun invalidWorkspaceSeedIsNotPublishedAndBadDiskIsNeverReplaced() {
        val files = RuntimeFiles(tmp.root) { Long.MAX_VALUE }
        val disk = File(tmp.root, "workspace.ext4")
        files.install(spec, { pack(sample) }) {}
        assertThrows(java.io.IOException::class.java) {
            files.install(withWorkspace, { pack(sample.reversedArray()) }) {}
        }
        assertFalse(disk.exists())
        assertFalse(File(tmp.root, "install.part").exists())
        disk.writeText("truncated")
        assertThrows(java.io.IOException::class.java) {
            files.install(withWorkspace, { error("must not reseed") }) {}
        }
        assertEquals("truncated", disk.readText())
    }

    @Test fun workspaceMustNotClobberADiskCreatedDuringInstallation() {
        val files = RuntimeFiles(tmp.root) { Long.MAX_VALUE }
        val disk = File(tmp.root, "workspace.ext4")
        files.install(spec, { pack(sample) }) {}
        assertThrows(java.io.IOException::class.java) {
            files.install(withWorkspace, { disk.writeText("existing"); pack(sample) }) {}
        }
        assertEquals("existing", disk.readText())
        assertFalse(File(tmp.root, "install.part").exists())
    }

    @Test fun sparseSystemUpdateHonorsReserveAndKeepsOldDiskOnFailure() {
        val system = File(tmp.root, "linux.ext4")
        val reserve = 192L * 1024 * 1024
        RuntimeFiles(tmp.root) { Long.MAX_VALUE }.install(withWorkspace, { pack(sample) }) {}
        fun refresh(data: ByteArray) {
            val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            val manifest = withWorkspace.replace("linux.ext4 ${sample.size} $digest", "linux.ext4 ${data.size} $hash")
            RuntimeFiles(tmp.root) { reserve + 512 * 1024 }.install(manifest, { pack(data) }) {}
        }
        val sparse = ByteArray(2 * 1024 * 1024).apply { this[lastIndex] = 1 }
        assertThrows(NoRuntimeSpace::class.java) { refresh(ByteArray(sparse.size) { 2 }) }
        assertFalse(File(tmp.root, "install.part").exists())
        assertArrayEquals(sample, system.readBytes())
        refresh(sparse)
        assertArrayEquals(sparse, system.readBytes())
        assertArrayEquals(sample, File(tmp.root, "workspace.ext4").readBytes())
    }

    @Test fun freeSpaceCheckIncludesNewWorkspace() {
        val files = RuntimeFiles(tmp.root) { 192L * 1024 * 1024 + 3 * sample.size }
        assertThrows(NoRuntimeSpace::class.java) {
            files.install(withWorkspace, { error("must preflight all missing disks") }) {}
        }
    }

    @Test fun incompleteManifestCannotLeaveAnUncheckedCachedDisk() {
        val files = RuntimeFiles(tmp.root) { Long.MAX_VALUE }
        assertThrows(IllegalArgumentException::class.java) {
            files.install(spec.substringBeforeLast("\n"), { pack(sample) }) {}
        }
    }

    @Test fun corruptAndOversizedInputNeverBecomesInstalled() {
        val root = tmp.root
        for (wrong in listOf("fake guest", "test guest!", "short")) {
            assertThrows(java.io.IOException::class.java) {
                RuntimeFiles(root) { Long.MAX_VALUE }.install(spec, { pack(wrong.toByteArray()) }) {}
            }
            assertFalse(File(root, "Image").exists())
        }
    }

    @Test fun validatesCacheRepairsCorruptionAndDoesNotReinstallOnRestart() {
        var reads = 0
        val files = RuntimeFiles(tmp.root) { Long.MAX_VALUE }
        val load = { _: String -> reads++; pack(sample) }
        files.install(spec, load) {}
        files.install(spec, load) {}
        assertEquals(3, reads)
        File(tmp.root, "Image").writeText("fake guest")
        files.install(spec, load) {}
        assertEquals(4, reads)
        assertArrayEquals(sample, File(tmp.root, "Image").readBytes())
    }

    @Test fun externalDiskPressureDuringExtractionRetainsTheReserve() {
        var free = Long.MAX_VALUE
        val files = RuntimeFiles(tmp.root) { free }
        assertThrows(NoRuntimeSpace::class.java) {
            files.install(spec, { free = 1L; pack(sample) }) {}
        }
        assertFalse(File(tmp.root, "Image").exists())
        assertFalse(File(tmp.root, "install.part").exists())
    }

    @Test fun noSpaceRejectedBeforeUnpacking() {
        assertThrows(NoRuntimeSpace::class.java) {
            RuntimeFiles(tmp.root) { 0L }.install(spec, { error("should not open the disk") }) {}
        }
    }

    @Test fun pathTraversalAndCancellationAreRejected() {
        val files = RuntimeFiles(tmp.root) { Long.MAX_VALUE }
        assertThrows(IllegalArgumentException::class.java) {
            files.install("../$spec", { pack(sample) }) {}
        }
        assertThrows(InterruptedException::class.java) {
            files.install(spec, { pack(sample) }) { throw InterruptedException() }
        }
        assertFalse(File(tmp.root, "Image").exists())
    }
}
