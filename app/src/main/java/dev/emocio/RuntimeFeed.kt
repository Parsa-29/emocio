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
    private val downloader = ResumableDownload(base, cache, checkRunning)

    private fun read(name: String): String {
        checkRunning()
        val request = URL(base + name).openConnection() as HttpURLConnection
        try {
            request.useCaches = false
            request.instanceFollowRedirects = false
            request.connectTimeout = 15000
            request.readTimeout = 15000
            request.setRequestProperty("Accept-Encoding", "identity")
            if (request.responseCode != 200) throw InstallError("download")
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
        val installer = RuntimeInstaller(root, key, {
            progress("fetch", 0, null)
            try {
                read("catalog.sig").trim() + "\n" + read("catalog.txt")
            } catch (e: InstallError) {
                throw e
            } catch (e: IOException) {
                throw InstallError("download", e)
            }
        }, { image ->
            val rate = DownloadRate(image.packed)
            val file = try {
                downloader.fetch(image.digest + "." + image.name + ".acimg", image.packed, image.digest) {
                    progress("fetch", (it * 100 / image.packed).toInt(),
                        rate.sample(it, android.os.SystemClock.elapsedRealtime()))
                }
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
        }, { root.usableSpace })
        return try {
            installer.prepare(terminal, update) { progress("verify", it, null) }
        } catch (e: NoRuntimeSpace) {
            throw e
        } catch (e: InstallError) {
            throw e
        } catch (e: IOException) {
            throw InstallError("integrity", e)
        }
    }
}
