package dev.emocio

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest

/** One installer owns the private download directory. Recheck cached bytes on every fetch. */
internal class ResumableDownload(
    base: String,
    private val cache: File,
    private val checkRunning: () -> Unit,
    private val open: (URL) -> HttpURLConnection
) {
    var authorize: (HttpURLConnection) -> Unit = {}

    constructor(base: String, cache: File, checkRunning: () -> Unit) :
        this(base, cache, checkRunning, { it.openConnection() as HttpURLConnection })

    private val origin = URI.create(base).also {
        require((BuildConfig.INSTALLER_LAB && base == BuildConfig.RUNTIME_BASE) ||
            (it.scheme == "https" && !it.host.isNullOrBlank() && it.rawUserInfo == null &&
                it.rawQuery == null && it.rawFragment == null && it.rawPath.endsWith("/") &&
                it.rawPath.matches(Regex("/([a-zA-Z0-9_-]+/)*"))))
    }

    fun fetch(name: String, bytes: Long, sha256: String, progress: (Long) -> Unit): File {
        require(name.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")))
        require(bytes > 0 && sha256.matches(Regex("[a-f0-9]{64}")))
        checkRunning()
        if (!cache.isDirectory && !cache.mkdirs()) throw IOException("Download directory unavailable")
        val part = File(cache, "$sha256.part")
        if (Files.exists(part.toPath(), NOFOLLOW_LINKS) && !Files.isRegularFile(part.toPath(), NOFOLLOW_LINKS))
            throw IOException("Invalid download cache")
        if (part.length() > bytes) Files.delete(part.toPath())

        val buffer = ByteArray(256 * 1024)
        // Retry once from zero if an existing prefix was stale or the server rejects the offset.
        repeat(2) {
            checkRunning()
            val offset = part.length()
            if (bytes - offset > cache.usableSpace - 192L * 1024 * 1024) throw NoRuntimeSpace()
            val hash = MessageDigest.getInstance("SHA-256")
            if (offset > 0) part.inputStream().use { input ->
                while (true) {
                    checkRunning()
                    val n = input.read(buffer)
                    if (n < 0) break
                    hash.update(buffer, 0, n)
                }
            }
            progress(offset)
            if (offset < bytes) {
                checkRunning()
                if (!transfer(name, part, bytes, offset, hash, buffer, progress)) return@repeat
            }
            checkRunning()
            if (part.length() == bytes && hash.digest().joinToString("") { "%02x".format(it) } == sha256)
                return part
            Files.deleteIfExists(part.toPath())
            if (offset == 0L) throw IOException("Download checksum mismatch")
        }
        throw IOException("Download checksum mismatch")
    }

    /** A rejected offset signals the caller to retry from scratch. I/O failures retain the prefix. */
    private fun transfer(
        name: String, part: File, bytes: Long, offset: Long, hash: MessageDigest,
        buffer: ByteArray, progress: (Long) -> Unit
    ): Boolean {
        val connection = open(origin.resolve(name).toURL())
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
            authorize(connection)
            val start = when (connection.responseCode) {
                200 -> {
                    hash.reset()
                    0L
                }
                206 -> {
                    val expected = "bytes $offset-${bytes - 1}/$bytes"
                    if (offset == 0L || connection.getHeaderField("Content-Range") != expected) {
                        Files.deleteIfExists(part.toPath())
                        throw IOException("Unexpected download range")
                    }
                    offset
                }
                416 -> {
                    if (offset == 0L) throw IOException("Download range rejected")
                    Files.delete(part.toPath())
                    return false
                }
                else -> throw httpFailure(connection.responseCode)
            }
            val length = connection.getHeaderField("Content-Length")
            if (length != null && length.toLongOrNull() != bytes - start)
                throw IOException("Unexpected download length")
            connection.inputStream.use { input ->
                FileOutputStream(part, start > 0).use { output ->
                    var count = start
                    if (start != offset) progress(start)
                    while (count < bytes) {
                        checkRunning()
                        val n = input.read(buffer, 0, minOf(bytes - count, buffer.size.toLong()).toInt())
                        if (n < 0) throw EOFException("Incomplete download")
                        output.write(buffer, 0, n)
                        hash.update(buffer, 0, n)
                        count += n
                        progress(count)
                    }
                    checkRunning()
                    if (input.read() != -1) {
                        Files.delete(part.toPath())
                        throw IOException("Oversized download")
                    }
                    output.fd.sync()
                }
            }
            return true
        } finally {
            connection.disconnect()
        }
    }
}
