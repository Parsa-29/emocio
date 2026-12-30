package dev.emocio

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

data class StoragePlan(val fresh: Long, val needed: Long, val replacement: Long)

class NoRuntimeSpace : IOException()

/** Verify immutable files on every start. Verify the mutable workspace seed only at creation. */
class RuntimeFiles(private val root: File, private val images: File = root,
                   private val allocated: Map<String, Long> = emptyMap(),
                   private val available: () -> Long) {
    internal var verified: ((Int, Long) -> Unit)? = null
    private data class Asset(val name: String, val bytes: Long, val digest: String)

    private val reserve = RuntimeResources.reserveBytes
    private val workspace = "workspace.ext4"
    private val terminal = "terminal.ext4"

    private fun fileFor(name: String) = File(if (name == workspace || name == terminal) root else images, name)
    private fun Asset.required() = allocated[name] ?: bytes

    private fun parse(manifest: String): List<Asset> {
        val base = listOf("Image", "initrd", "linux.ext4")
        val assets = manifest.trim().lines().map { row ->
            val fields = row.split(" ")
            require(fields.size == 3)
            require(fields[2].matches(Regex("[0-9a-f]{64}")))
            Asset(fields[0], fields[1].toLong(), fields[2]).also {
                require(it.bytes in 1..2_147_483_648L)
            }
        }
        val names = assets.map { it.name }
        require(names == base || names == base + workspace || names == base + terminal)
        return assets
    }

    // A quick estimate. Installation still verifies every immutable byte before use.
    fun estimate(manifest: String): StoragePlan {
        val assets = parse(manifest)
        val previous = runCatching { parse(File(images, "installed").readText()) }.getOrDefault(emptyList())
        var missing = 0L
        var replacement = 0L
        for (asset in assets) {
            val file = fileFor(asset.name)
            if (!file.isFile) missing += asset.required()
            else if (asset.name != workspace && asset.name != terminal &&
                (asset !in previous || file.length() != asset.bytes)) replacement += asset.required()
        }
        return StoragePlan(assets.sumOf { it.bytes } + reserve, missing + replacement + reserve, replacement)
    }

    fun install(manifest: String, open: (String) -> InputStream, progress: (Int) -> Unit) {
        val assets = parse(manifest)
        val total = assets.sumOf { it.bytes }
        val part = File(images, "install.part")
        Files.deleteIfExists(part.toPath())
        if (available() < assets.filter { !fileFor(it.name).isFile }.sumOf { it.required() } + reserve)
            throw NoRuntimeSpace()

        val buffer = ByteArray(256 * 1024)
        var completed = 0L
        for ((index, asset) in assets.withIndex()) {
            val file = fileFor(asset.name)
            val systemUpdate = asset.name == "linux.ext4" && file.isFile
            val sparse = systemUpdate || asset.name in allocated
            fun matches(input: InputStream, output: OutputStream?): Boolean {
                val hash = MessageDigest.getInstance("SHA-256")
                var count = 0L
                // Charge only allocated blocks during replacement. Keep the old image
                // until the entire new logical image has been hashed and synced.
                val source = java.io.DataInputStream(input)
                var budget = Long.MAX_VALUE
                var untilRefresh = 0L
                while (count < asset.bytes) {
                    val n = minOf(buffer.size.toLong(), asset.bytes - count).toInt()
                    source.readFully(buffer, 0, n)
                    count += n
                    hash.update(buffer, 0, n)
                    if ((asset.name == terminal || sparse) && output is java.io.FileOutputStream &&
                        (0 until n).all { buffer[it] == 0.toByte() } && count < asset.bytes) {
                        // Sparse holes retain future room for APK updates on the emulator.
                        output.channel.position(count)
                    } else if (output != null) {
                        // Re-sample while extracting large images so another app cannot
                        // silently consume the space reserved at the initial preflight.
                        if (untilRefresh <= 0) {
                            budget = minOf(budget, available() - reserve)
                            untilRefresh = 4L * 1048576
                        }
                        if (budget < n) throw NoRuntimeSpace()
                        budget -= n
                        untilRefresh -= n
                        output.write(buffer, 0, n)
                    }
                    // A cached image can still fail its digest. Credit it only once validated.
                    if (output != null) verified?.invoke(index, count)
                    progress(((completed + count) * 100 / total).toInt())
                }
                return source.read() == -1 && hash.digest().joinToString("") { "%02x".format(it) } == asset.digest
            }
            val seed = asset.name == workspace || asset.name == terminal
            val cached = if (seed) {
                val exists = Files.exists(file.toPath(), NOFOLLOW_LINKS)
                if (exists && (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) || file.length() != asset.bytes))
                    throw IOException("Invalid workspace disk")
                exists
            } else {
                file.length() == asset.bytes && file.inputStream().use { matches(it, null) }
            }
            if (!cached) {
                if (!systemUpdate && available() < asset.required() + reserve) throw NoRuntimeSpace()
                try {
                    open(asset.name + ".acimg").use { raw ->
                        GZIPInputStream(raw, 128 * 1024).use { input ->
                            part.outputStream().use { out ->
                                if (!matches(input, out)) throw IOException("Invalid ${asset.name}")
                                out.fd.sync()
                            }
                        }
                    }
                    if (available() < reserve) throw NoRuntimeSpace()
                    if (seed) {
                        // One app-private writer. Same directory, no overwrite, no hard link on Android.
                        Files.move(part.toPath(), file.toPath())
                    } else {
                        Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                } finally {
                    Files.deleteIfExists(part.toPath())
                }
            }
            verified?.invoke(index, asset.bytes)
            completed += asset.bytes
            if (seed && cached) progress(100)
        }
        File(images, "installed").writeText(manifest)
    }
}
