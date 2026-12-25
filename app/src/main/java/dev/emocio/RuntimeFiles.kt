package dev.emocio

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

class NoRuntimeSpace : IOException()

/** Install one immutable disk generation at a time, validating cached bytes on every start. */
class RuntimeFiles(private val root: File, private val available: () -> Long) {
    private data class Asset(val name: String, val bytes: Long, val digest: String)

    fun install(manifest: String, open: (String) -> InputStream, progress: (Int) -> Unit) {
        val assets = manifest.trim().lines().map { row ->
            val fields = row.split(" ")
            require(fields.size == 3 && fields[0] in setOf("Image", "initrd", "linux.ext4"))
            require(fields[2].matches(Regex("[0-9a-f]{64}")))
            Asset(fields[0], fields[1].toLong(), fields[2]).also {
                require(it.bytes in 1..2_147_483_648L)
            }
        }
        require(assets.map { it.name } == listOf("Image", "initrd", "linux.ext4"))
        val total = assets.sumOf { it.bytes }
        val part = File(root, "install.part")
        Files.deleteIfExists(part.toPath())
        val reserve = 192L * 1024 * 1024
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
                    output?.write(buffer, 0, n)
                    progress(((completed + count) * 100 / total).toInt())
                }
                return count == asset.bytes && hash.digest().joinToString("") { "%02x".format(it) } == asset.digest
            }
            val cached = file.length() == asset.bytes && file.inputStream().use { matches(it, null) }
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
                    Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(part.toPath())
                }
            }
            completed += asset.bytes
        }
        File(root, "installed").writeText(manifest)
    }
}
