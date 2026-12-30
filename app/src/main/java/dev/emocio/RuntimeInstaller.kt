package dev.emocio

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

// Preserve offline boot for beta 1. New installations and explicit updates need agent telemetry.
internal fun minimumCatalog(productionSetup: Boolean, installed: Boolean, update: Boolean) = when {
    !productionSetup -> 1L
    installed && !update -> 2L
    else -> 3L
}

internal class InstallError(val kind: String, cause: Throwable? = null) : IOException(kind, cause)

internal data class GuestImage(val name: String, val bytes: Long, val sha: String,
                               val packed: Long, val digest: String, val allocated: Long)

internal data class RuntimeCatalog(val version: Long, val files: List<GuestImage>) {
    companion object {
        private val names = listOf("Image", "initrd", "linux.ext4", "workspace.ext4", "terminal.ext4")
        private val hash = Regex("[0-9a-f]{64}")

        fun verify(record: String, key: String): RuntimeCatalog {
            try {
                require(record.length in 1..4096 && '\n' in record)
                val body = record.substringAfter('\n')
                val decoder = Base64.getDecoder()
                val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decoder.decode(key)))
                val verifier = Signature.getInstance("SHA256withECDSA")
                verifier.initVerify(publicKey)
                verifier.update(body.toByteArray())
                require(verifier.verify(decoder.decode(record.substringBefore('\n'))))
                val lines = body.removeSuffix("\n").split('\n')
                require(lines.size == 6 && lines[0].startsWith("emocio-1 "))
                val version = lines.first().substringAfter(' ').toLong()
                require(version > 0)
                return RuntimeCatalog(version, names.mapIndexed { index, expected ->
                    val f = lines[index + 1].split(" ")
                    require(f.size == 6 && f[0] == expected && hash.matches(f[2]) && hash.matches(f[4]))
                    val bytes = f[1].toLong()
                    val packed = f[3].toLong()
                    val allocated = f[5].toLong()
                    require(bytes in 1..2147483648L && packed in 1..2147483648L && allocated in 1..bytes)
                    GuestImage(expected, bytes, f[2], packed, f[4], allocated)
                })
            } catch (e: Exception) {
                throw InstallError("catalog", e)
            }
        }
    }
}

internal class PreparedRuntime(val images: File, val activate: () -> Unit)

/** The session worker is the single writer. Never replace a working generation before AC READY. */
internal class RuntimeInstaller(
    private val root: File,
    private val publicKey: String,
    private val catalog: () -> String,
    private val open: (GuestImage) -> InputStream,
    private val available: () -> Long,
    private val minimumVersion: Long = 1L
) {
    var plan: (List<GuestImage>) -> Unit = {}
    var verified: ((Int, Long) -> Unit)? = null
    private val active = root.resolve("active")

    fun prepare(terminal: Boolean, update: Boolean, progress: (Int) -> Unit): PreparedRuntime {
        val stored = if (active.exists()) active.readText() else null
        val previous = stored?.let { RuntimeCatalog.verify(it, publicKey) }
        // The original guest predates the setup protocol. Stage its successor before boot.
        val record = if (update || previous == null || previous.version < minimumVersion) catalog() else stored
        val target = if (stored == record && previous != null) previous else RuntimeCatalog.verify(record, publicKey)
        if (target.version < minimumVersion ||
            (previous != null && target != previous && target.version <= previous.version))
            throw InstallError("catalog")

        val images = File(root, "guest-${target.version}")
        if (!images.isDirectory && !images.mkdir()) throw IOException("Unable to stage guest")
        // Reclaim abandoned staging directories only. No project disks live here.
        if (previous == null || target != previous) root.listFiles()?.filter { it.name.matches(Regex("guest-[0-9]+")) &&
            it != images && it.name != "guest-${previous?.version}" }?.forEach { it.deleteRecursively() }
        val disk = if (terminal) "terminal.ext4" else "workspace.ext4"
        val marker = File(root, "$disk.created")
        if (marker.exists() && !File(root, disk).isFile) throw InstallError("storage")
        val selected = target.files.filter { !it.name.endsWith(".ext4") || it.name == disk || it.name == "linux.ext4" }
        val manifest = selected.joinToString("\n") { "${it.name} ${it.bytes} ${it.sha}" }
        val sizes = selected.associate { it.name to it.allocated }
        val files = RuntimeFiles(root, images, sizes, available)
        // Only the progress budget omits an existing mutable disk. Never alter signed input.
        plan(selected.map { if (it.name == disk && File(root, disk).isFile) it.copy(packed = 0) else it })
        files.verified = verified
        files.install(manifest, { name ->
            val image = selected.single { it.name + ".acimg" == name }
            // The expanded image and the archive coexist until verification. A resumed
            // archive's prefix already counts against free space, so charge only its tail.
            val part = root.resolve("downloads/${image.digest}.part")
            val prefix = part.length().takeIf { it in 1..image.packed && part.isFile } ?: 0L
            if (available() < RuntimeResources.reserveBytes + image.allocated + image.packed - prefix)
                throw NoRuntimeSpace()
            open(image)
        }, progress)
        if (!marker.exists() && !marker.createNewFile()) throw IOException("Missing disk marker")
        return PreparedRuntime(images) {
            if (record != stored) {
                val staged = root.resolve("active.new")
                staged.outputStream().use { it.write(record.toByteArray()); it.fd.sync() }
                Files.move(staged.toPath(), active.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                if (previous != null && previous.version != target.version)
                    root.resolve("guest-${previous.version}").deleteRecursively()
            }
        }
    }
}
