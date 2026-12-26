package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class TerminalHttpTest {
    private val host = "127.0.0.1:18787"
    private val get = "GET / HTTP/1.1\r\nHost: $host\r\n"
    private val post = "POST /stream HTTP/1.1\r\nHost: $host\r\nOrigin: http://$host\r\n"

    private fun read(request: String) = TerminalHttp.read(request.byteInputStream())
    private fun reject(request: String) {
        assertThrows(IOException::class.java) { read(request) }
    }

    @Test fun readsBrowserRequestsWithoutWaitingForEndOfConnection() {
        val asset = read(get.replace("/ ", "/addon-fit.js ") + "\r\n")
        assertEquals("GET", asset.method)
        assertEquals("/addon-fit.js", asset.path)
        val stream = read(post + "AuThOrIzAtIoN:\tBearer test  \r\n\r\n")
        assertEquals("POST", stream.method)
        assertEquals("/stream", stream.path)
        assertEquals("Bearer test", stream.headers["authorization"])
        assertEquals(0, stream.body.size)
    }

    @Test fun enforcesExactLoopbackHostAndPostOrigin() {
        reject("GET / HTTP/1.1\r\n\r\n")
        reject(get.replace(host, "localhost:18787") + "\r\n")
        reject(get.replace("GET", "POST") + "\r\n")
        reject(post.replace("http://$host", "null") + "\r\n")
        reject(post.replace("http://$host", "http://$host.example") + "\r\n")
    }

    @Test fun rejectsAmbiguousOrMalformedHeaders() {
        for (field in listOf(
            "hOsT: $host", "ORIGIN: http://$host", "Authorization: one\r\nauthorization: two",
            "Content-Length: 0\r\ncontent-length: 0", "Transfer-Encoding: chunked",
            "Transfer-Encoding: identity", "Bad Name: value", " Authorization: two", "Host : x",
            "MissingColon", "X-Test: unsafe\u0000", "X-Test: unsafe\n", "X-Test: unsafe\r"
        )) reject(post + field + "\r\n\r\n")
        reject(get.replace("\r\n", "\n") + "\n")
        reject(get)
    }

    @Test fun acceptsOnlySimpleOriginFormPathsAndSupportedHttp() {
        for (path in listOf("/..", "/./", "/x/../file", "//x", "/%2e%2e/", "/a\\b",
            "/?key=value", "http://$host/", "/" + "x".repeat(1024))) {
            reject(get.replace("/ ", "$path ") + "\r\n")
        }
        reject(get.replace("GET", "PUT") + "\r\n")
        reject(get.replace("1.1", "1.0") + "\r\n")
    }

    @Test fun boundsAllHeadersIncludingFinalCrlf() {
        val prefix = get + "X-Padding: "
        val padded = prefix.padEnd(16384 - 4, 'a')
        assertEquals("/", read(padded + "\r\n\r\n").path)
        reject(padded + "b\r\n\r\n")
    }

    @Test fun preservesBinaryInputAndReadsOnlyDeclaredLength() {
        val input = post.replace("/stream", "/input") + "Content-Length: 16384\r\n\r\n"
        val body = ByteArray(16384) { it.toByte() }
        val request = (input.toByteArray() + body + get.toByteArray()).inputStream()
        assertArrayEquals(body, TerminalHttp.read(request).body)
        assertEquals(get.length, request.available())
    }

    @Test fun rejectsInvalidTruncatedAndOversizeBodies() {
        for (length in listOf("", "+1", "-1", "0, 0", "2", "9999999999999")) {
            reject(post + "Content-Length: $length\r\n\r\nx")
        }
        reject(post + "Content-Length: 16385\r\n\r\n" + "x".repeat(16385))
        reject(get + "Content-Length: 1\r\n\r\nx")
    }

    @Test fun responsesAreCloseDelimitedForStreamsOnlyAndStaySameOrigin() {
        val stream = TerminalHttp.headers(200, "application/octet-stream", null, 42).decodeToString()
        assertTrue(stream.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(stream.endsWith("\r\n\r\n"))
        for (header in listOf("Connection: close", "X-Replay-Bytes: 42", "Cache-Control: no-store",
            "Content-Type: application/octet-stream", "Cross-Origin-Resource-Policy: same-origin",
            "Referrer-Policy: no-referrer", "X-Content-Type-Options: nosniff",
            "Content-Security-Policy: default-src 'none'", "frame-ancestors 'none'")) {
            assertTrue(header, stream.contains(header))
        }
        for (header in listOf("Content-Length", "Transfer-Encoding", "Access-Control-")) {
            assertFalse(stream.contains(header, ignoreCase = true))
        }
        val page = TerminalHttp.headers(200, "text/html", 123).decodeToString()
        assertTrue(page.contains("Content-Length: 123\r\n"))
        assertFalse(page.contains("X-Replay-Bytes"))
        for (code in listOf(204, 400, 401, 403, 404, 409, 410, 503)) {
            val response = TerminalHttp.headers(code, "text/plain", 0).decodeToString()
            assertTrue(response.startsWith("HTTP/1.1 $code "))
            if (code == 204) assertFalse(response.contains("Content-Length"))
        }
    }
}
