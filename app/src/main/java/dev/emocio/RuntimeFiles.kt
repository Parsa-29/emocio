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
class RuntimeFiles(private val root: File, private val available: () -> Long) {
    private data class Asset(val name: String, val bytes: Long, val digest: String)

    private val reserve = 192L * 1024 * 1024
    private val workspace = "workspace.ext4"
    private val terminal = "terminal.ext4"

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
        val previous = runCatching { parse(File(root, "installed").readText()) }.getOrDefault(emptyList())
        var missing = 0L
        var replacement = 0L
        for (asset in assets) {
            val file = File(root, asset.name)
            if (!file.isFile) missing += asset.bytes
            else if (asset.name != workspace && asset.name != terminal &&
                (asset !in previous || file.length() != asset.bytes)) replacement += asset.bytes
        }
        return StoragePlan(assets.sumOf { it.bytes } + reserve, missing + replacement + reserve, replacement)
    }

    fun install(manifest: String, open: (String) -> InputStream, progress: (Int) -> Unit) {
        val assets = parse(manifest)
        val total = assets.sumOf { it.bytes }
        val part = File(root, "install.part")
        Files.deleteIfExists(part.toPath())
        if (available() < assets.filter { !File(root, it.name).isFile }.sumOf { it.bytes } + reserve)
            throw NoRuntimeSpace()

        val buffer = ByteArray(256 * 1024)
        var completed = 0L
        for (asset in assets) {
            val file = File(root, asset.name)
            fun matches(input: InputStream, output: OutputStream?): Boolean {
                val hash = MessageDigest.getInstance("SHA-256")
                var count = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    if (count > asset.bytes) return false
                    hash.update(buffer, 0, n)
                    if (asset.name == terminal && output is java.io.FileOutputStream &&
                        (0 until n).all { buffer[it] == 0.toByte() } && count < asset.bytes) {
                        // Sparse holes retain future room for APK updates on the emulator.
                        output.channel.position(count)
                    } else output?.write(buffer, 0, n)
                    progress(((completed + count) * 100 / total).toInt())
                }
                return count == asset.bytes && hash.digest().joinToString("") { "%02x".format(it) } == asset.digest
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
                if (available() < asset.bytes + reserve) throw NoRuntimeSpace()
                try {
                    open(asset.name + ".acimg").use { raw ->
                        GZIPInputStream(raw, 128 * 1024).use { input ->
                            part.outputStream().use { out ->
                                if (!matches(input, out)) throw IOException("Invalid ${asset.name}")
                                out.fd.sync()
                            }
                        }
                    }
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
            completed += asset.bytes
            if (seed && cached) progress(100)
        }
        File(root, "installed").writeText(manifest)
    }
}
