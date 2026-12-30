package dev.emocio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeInstallerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private val key = Base64.getEncoder().encodeToString(pair.public.encoded)
    private val names = listOf("Image", "initrd", "linux.ext4", "workspace.ext4", "terminal.ext4")
    private val plain = "payload".toByteArray()
    private val gzip = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(plain) } }.toByteArray()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun catalog(version: Long = 1) = "emocio-1 $version\n" + names.joinToString("") {
        "$it ${plain.size} ${sha(plain)} ${gzip.size} ${sha(gzip)} ${plain.size}\n"
    }
    private fun signed(text: String): String {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(pair.private)
        sig.update(text.toByteArray())
        return Base64.getEncoder().encodeToString(sig.sign()) + "\n" + text
    }

    private var online = true
    private var remote = signed(catalog())
    private val reads = mutableListOf<String>()
    private val root get() = tmp.root
    private fun installer(minimum: Long = 1L) = RuntimeInstaller(root, key, { check(online); remote }, { asset ->
        check(online)
        reads.add(asset.name)
        gzip.inputStream()
    }, { Long.MAX_VALUE }, minimumVersion = minimum)
    private fun prepare(update: Boolean = false, terminal: Boolean = true) =
        installer().prepare(terminal, update) { }

    @Test fun activeBetaOneCanBootOfflineButNewInstallsAndExplicitUpdatesRequireThree() {
        assertEquals(1L, minimumCatalog(false, false, false))
        assertEquals(3L, minimumCatalog(true, false, false))
        assertEquals(3L, minimumCatalog(true, true, true))
        remote = signed(catalog(2))
        prepare().activate()
        online = false
        installer(minimumCatalog(true, true, false)).prepare(true, false) {}.activate()
        online = true
        assertThrows(InstallError::class.java) {
            installer(minimumCatalog(true, true, true)).prepare(true, true) {}
        }
    }

    @Test fun reserveIncludesThePackedFileWhileItsImageIsBeingExpanded() {
        val reserve = 192L * 1024 * 1024
        // Room for the four expanded files, but no room for the compressed transfer.
        val tight = RuntimeInstaller(root, key, { remote }, { error("unsafe download") },
            { reserve + 4 * plain.size })
        assertThrows(NoRuntimeSpace::class.java) { tight.prepare(true, false) {} }
        assertFalse(root.resolve("active").exists())
        assertFalse(root.resolve("terminal.ext4").exists())
    }

    @Test fun existingProjectDiskIsNotPartOfRemainingNetworkBudget() {
        prepare().activate()
        remote = signed(catalog(2))
        var planned = emptyList<GuestImage>()
        installer().apply { plan = { planned = it } }.prepare(true, true) {}
        assertEquals("terminal.ext4", planned.last().name)
        assertEquals(0L, planned.last().packed)
        assertTrue(planned.first().packed > 0)
    }

    @Test fun installRequiresReadinessThenRestartsOfflineAndRepairsOnlyDamagedFiles() {
        val ready = prepare()
        assertFalse(File(root, "active").exists())
        assertEquals(names.filter { it != "workspace.ext4" }, reads)
        ready.activate()
        val disk = root.resolve("terminal.ext4")
        disk.writeText("project")
        online = false
        reads.clear()
        prepare().activate()
        assertTrue(reads.isEmpty())
        online = true
        ready.images.resolve("Image").writeText("corrupt")
        prepare().activate()
        assertEquals(listOf("Image"), reads)
        prepare(terminal = false).activate()
        assertEquals(listOf("Image", "workspace.ext4"), reads)
        assertEquals("project", disk.readText())
        assertTrue(disk.delete())
        assertThrows(IOException::class.java) { prepare() }
        assertFalse(disk.exists())
    }

    @Test fun onboardingRequiresACapableGuestAndKeepsTheExistingDisk() {
        val beta = installer(2)
        assertThrows(InstallError::class.java) { beta.prepare(true, false) {} }
        assertTrue(reads.isEmpty())
        prepare().activate()
        root.resolve("terminal.ext4").writeText("project")
        remote = signed(catalog(2))
        val upgraded = beta.prepare(true, false) {}
        assertEquals("guest-2", upgraded.images.name)
        upgraded.activate()
        online = false
        assertEquals(upgraded.images, beta.prepare(true, false) {}.images)
        assertEquals("project", root.resolve("terminal.ext4").readText())
    }

    @Test fun badCatalogsNeverStartDownloads() {
        for (text in listOf(catalog().replace("Image ", "../x "), catalog().replace("initrd ", "Image "),
            catalog().replace(" 7 ", " -7 "), catalog().repeat(2), catalog(0))) {
            remote = signed(text)
            assertThrows(IOException::class.java) { prepare() }
        }
        remote = signed(catalog()).replace("emocio-1 1", "emocio-1 2")
        assertThrows(IOException::class.java) { prepare() }
        assertTrue(reads.isEmpty())
    }

    @Test fun updatesSwitchOnlyAfterReadyAndRefuseDowngradeOrSameVersionMutation() {
        val first = prepare()
        first.activate()
        root.resolve("terminal.ext4").writeText("project")
        remote = signed(catalog(2))
        val candidate = prepare(true)
        assertNotEquals(first.images, candidate.images)
        online = false
        assertEquals(first.images, prepare().images)
        candidate.activate()
        assertEquals(candidate.images, prepare().images)
        assertEquals("project", root.resolve("terminal.ext4").readText())
        online = true
        for (text in listOf(catalog(1), catalog(2).replace(sha(plain), "0".repeat(64)))) {
            remote = signed(text)
            assertThrows(IOException::class.java) { prepare(true) }
        }
    }

    @Test fun releaseAndLabTargetsCannotOverlap() {
        val phone = RuntimeTarget(false, true, false, 36, "arm64-v8a", 4096, true, production = true)
        assertNull(phone.blocker())
        assertNotNull(phone.copy(virtual = true).blocker())
        val lab = phone.copy(pilot = false, virtual = true)
        assertNull(lab.blocker())
        assertNotNull(lab.copy(virtual = false).blocker())
        assertNotNull(lab.copy(production = false).blocker())
    }
}
