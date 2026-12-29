package dev.emocio

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ResumableDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base = "https://runtime.example.invalid/"
    private val name = "linux.ext4.acimg"
    private val bytes = "abcdef".toByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val part get() = tmp.root.resolve("$digest.part")

    private class Reply(url: URL, val code: Int, val data: String, val range: String?) : HttpURLConnection(url) {
        override fun getResponseCode() = code
        override fun getHeaderField(name: String) = when {
            name.equals("Content-Range", true) -> range
            else -> null
        }
        override fun getInputStream() = data.byteInputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
    }

    private val requests = mutableListOf<Reply>()
    private fun server(code: Int, data: String, range: String? = null) =
        ResumableDownload(base, tmp.root, {}) { url -> Reply(url, code, data, range).also(requests::add) }

    @Test fun interruptedTransferResumesAndVerifiesBeforeReuse() {
        assertThrows(IOException::class.java) { server(200, "abc").fetch(name, 6, digest) {} }
        assertEquals("abc", part.readText())
        val progress = mutableListOf<Long>()
        val client = server(206, "def", "bytes 3-5/6")
        val file = client.fetch(name, 6, digest, progress::add)
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(6L, progress.last())
        assertEquals("bytes=3-", requests.last().getRequestProperty("Range"))
        assertEquals("identity", requests.last().getRequestProperty("Accept-Encoding"))
        assertEquals(base + name, requests.last().url.toString())
        assertTrue(requests.all { !it.instanceFollowRedirects && it.readTimeout > 0 && it.connectTimeout > 0 })
        assertEquals(file, client.fetch(name, 6, digest) {})
        assertEquals(2, requests.size)
    }

    @Test fun ignoredRangeAndCorruptCacheRestartFromZero() {
        part.writeText("abc")
        val client = server(200, "abcdef")
        val cached = client.fetch(name, 6, digest) {}
        assertArrayEquals(bytes, cached.readBytes())
        cached.writeText("badbad")
        assertArrayEquals(bytes, client.fetch(name, 6, digest) {}.readBytes())
        assertNull(requests.last().getRequestProperty("Range"))
    }

    @Test fun wrongRangeRedirectAndInvalidBodyCannotProduceAnArtifact() {
        part.writeText("abc")
        assertThrows(IOException::class.java) { server(206, "def", "bytes 0-2/6").fetch(name, 6, digest) {} }
        assertNotEquals("abcdef", if (part.exists()) part.readText() else "")
        assertThrows(IOException::class.java) { server(302, "abcdef").fetch(name, 6, digest) {} }
        for (data in listOf("abcdefg", "abcdeg")) {
            assertThrows(IOException::class.java) { server(200, data).fetch(name, 6, digest) {} }
            assertFalse(part.exists())
        }
        assertTrue(requests.size <= 8)
    }

    @Test fun invalidInputsAndInsufficientSpaceFailBeforeNetwork() {
        val forbidden = if (BuildConfig.INSTALLER_LAB && BuildConfig.RUNTIME_BASE == "http://127.0.0.1:18791/")
            "http://127.0.0.1:18792/" else "http://127.0.0.1:18791/"
        for (url in listOf(forbidden, "http://example.com/", "https://a@b/", base + "../", "https://host/?q=/")) {
            assertThrows(IllegalArgumentException::class.java) {
                ResumableDownload(url, tmp.root, {}) { error("unexpected connection") }.fetch(name, 6, digest) {}
            }
        }
        val client = server(200, "abcdef")
        for (bad in listOf("../a", "a?x", "/b", "%2e", "a#b")) {
            assertThrows(IllegalArgumentException::class.java) { client.fetch(bad, 6, digest) {} }
        }
        assertThrows(IllegalArgumentException::class.java) { client.fetch(name, 6, "../bad") {} }
        assertThrows(NoRuntimeSpace::class.java) { client.fetch(name, Long.MAX_VALUE, digest) {} }
        assertTrue(requests.isEmpty())
    }

    @Test fun stalePrefixOrRejectedOffsetRetriesOnlyOnceFromZero() {
        for (status in listOf(206, 416)) {
            part.writeText("bad")
            requests.clear()
            val client = ResumableDownload(base, tmp.root, {}) { url ->
                val response = if (requests.isEmpty()) Reply(url, status, "def", "bytes 3-5/6")
                    else Reply(url, 200, "abcdef", null)
                response.also(requests::add)
            }
            assertArrayEquals(bytes, client.fetch(name, 6, digest) {}.readBytes())
            assertEquals(listOf("bytes=3-", null), requests.map { it.getRequestProperty("Range") })
        }
    }

    @Test fun cancellationKeepsThePartialFileForResume() {
        var stopped = false
        val client = ResumableDownload(base, tmp.root, { if (stopped) throw InterruptedException() }) {
            Reply(it, 200, "abc", null)
        }
        assertThrows(InterruptedException::class.java) { client.fetch(name, 6, digest) { stopped = it > 0 } }
        assertEquals("abc", part.readText())
    }
}
