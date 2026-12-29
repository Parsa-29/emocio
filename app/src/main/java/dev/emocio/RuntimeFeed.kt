package dev.emocio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Android native code stays in the signed APK. The feed supplies guest images only. */
internal class RuntimeFeed(private val root: File, private val base: String, private val key: String,
                           private val checkRunning: () -> Unit) {
    private val cache = root.resolve("downloads")
    private val downloader = ResumableDownload(base, cache, checkRunning).apply {
        authorize = ::authorizeDevice
    }

    private fun authorizeDevice(connection: HttpURLConnection) {
        if (!BuildConfig.DEVICE_ENROLLMENT && !(BuildConfig.INSTALLER_LAB && BuildConfig.PRODUCTION_RELAY)) return
        val host = "download.emocio.dev"
        val expected = if (BuildConfig.ENROLLMENT_LAB) "http://127.0.0.1:18791/" else "https://$host/"
        check(base == expected && connection.url.toString() == base + connection.url.path.drop(1))
        val (id, device) = HostedRelay.prepare(checkNotNull(root.parentFile))
        val request = URL(base + "challenge").openConnection() as HttpURLConnection
        if (BuildConfig.DEVICE_ENROLLMENT) {
            request.setRequestProperty("X-Device-Id", id)
            connection.setRequestProperty("X-Device-Id", id)
        }
        val challenge = try {
            request.instanceFollowRedirects = false
            request.useCaches = false
            request.connectTimeout = 15000
            request.readTimeout = 15000
            request.requestMethod = "POST"
            if (request.responseCode != 200) throw httpFailure(request.responseCode)
            request.inputStream.use { stream ->
                val bytes = ByteArray(43)
                java.io.DataInputStream(stream).readFully(bytes)
                if (stream.read() != -1) throw InstallError("download")
                bytes.decodeToString().also { if (!SealedCrypto.canonical(it, 32)) throw InstallError("download") }
            }
        } finally { request.disconnect() }
        checkRunning()
        val message = listOf("GET", connection.url.path, connection.getRequestProperty("Range").orEmpty()).joinToString("\n")
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(message.toByteArray())
        connection.setRequestProperty("X-Device-Challenge", challenge)
        connection.setRequestProperty("X-Device-Signature", device.sign(id, challenge, digest, host))
    }

    private fun read(name: String): String {
        checkRunning()
        val request = URL(base + name).openConnection() as HttpURLConnection
        try {
            request.useCaches = false
            request.instanceFollowRedirects = false
            request.connectTimeout = 15000
            request.readTimeout = 15000
            request.setRequestProperty("Accept-Encoding", "identity")
            authorizeDevice(request)
            if (request.responseCode != 200) throw httpFailure(request.responseCode)
            return request.inputStream.use {
                val result = ByteArrayOutputStream()
                val buf = ByteArray(1024)
                while (true) {
                    checkRunning()
                    val n = it.read(buf)
                    if (n == -1) break
                    if (result.size() + n > 4096) throw InstallError("catalog")
                    result.write(buf, 0, n)
                }
                result.toByteArray().decodeToString()
            }
        } finally {
            request.disconnect()
        }
    }

    fun install(terminal: Boolean, update: Boolean, progress: (String, Int, DownloadRate.Estimate?) -> Unit): PreparedRuntime {
        var percent = 0
        fun backoff(delay: Long) {
            checkRunning()
            progress("retry", percent, null)
            repeat((delay / 100).toInt()) {
                Thread.sleep(100)
                checkRunning()
            }
        }
        lateinit var meter: InstallMeter
        lateinit var selected: List<GuestImage>
        val installer = RuntimeInstaller(root, key, {
            progress("catalog", 0, null)
            try {
                retryTransfer(::backoff) { read("catalog.sig").trim() + "\n" + read("catalog.txt") }
            } catch (e: InstallError) {
                throw e
            } catch (e: IOException) {
                throw InstallError("download", e)
            }
        }, { image ->
            val index = selected.indexOfFirst { it.name == image.name }
            val file = try {
                retryTransfer(::backoff) {
                    downloader.fetch(image.digest + "." + image.name + ".acimg", image.packed, image.digest) {
                        percent = meter.fetch(index, it)
                        progress("fetch", percent, meter.rate(index, it, android.os.SystemClock.elapsedRealtime()))
                    }
                }
            } catch (e: InstallError) {
                throw e
            } catch (e: NoRuntimeSpace) {
                throw e
            } catch (e: IOException) {
                throw InstallError("download", e)
            }
            // One packed image at a time. Retain interrupted transfers, release verified
            // archives after streaming to the separate, hashed installation file.
            object : FilterInputStream(file.inputStream()) {
                override fun close() {
                    super.close()
                    file.delete()
                }
            }
        }, { root.usableSpace }, minimumVersion =
            minimumCatalog(BuildConfig.SELF_SERVICE && !BuildConfig.INSTALLER_LAB,
                root.resolve("active").isFile, update))
        installer.plan = { images ->
            selected = images
            meter = InstallMeter(images.map { it.packed }, images.map { it.bytes })
        }
        installer.verified = { index, count ->
            percent = meter.verify(index, count)
            progress("verify", percent, null)
        }
        return try {
            installer.prepare(terminal, update) { checkRunning() }
        } catch (e: NoRuntimeSpace) {
            throw e
        } catch (e: InstallError) {
            throw e
        } catch (e: IOException) {
            throw InstallError("integrity", e)
        }
    }
}
