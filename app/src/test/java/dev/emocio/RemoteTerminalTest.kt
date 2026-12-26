package dev.emocio

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

class RemoteTerminalTest {
    private val origin = "https://10.0.2.2:18443"
    private val enrollment = "1".repeat(12)
    private val token = "a".repeat(43)
    private val statuses = LinkedBlockingQueue<BrowserStatus>()
    private val requests = LinkedBlockingQueue<Request>()
    private val keys = LinkedBlockingQueue<Pair<Int, ByteArray>>()
    private val source = PipedInputStream()
    private val relay = PipedOutputStream(source)
    @Volatile private var time = 0L
    private var pauseUpload = false
    private val uploadStarted = CountDownLatch(1)
    private val resumeUpload = CountDownLatch(1)
    private var openStatus = 200
    private var outputStatus = 204
    private var deviceToken: String? = token

    private inner class Request(url: URL) : HttpsURLConnection(url) {
        val body = ByteArrayOutputStream()
        val length get() = fixedContentLength
        override fun connect() {}
        override fun disconnect() {
            if (url.path == "/device/open") source.close()
            if (url.path == "/device/output") resumeUpload.countDown()
        }
        override fun usingProxy() = false
        override fun getCipherSuite() = error("unused")
        override fun getLocalCertificates() = error("unused")
        override fun getServerCertificates() = error("unused")
        override fun getOutputStream(): ByteArrayOutputStream {
            if (pauseUpload && url.path == "/device/output") {
                uploadStarted.countDown()
                try {
                    resumeUpload.await(3, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    // Model a stream becoming writable as the connection is cancelled.
                }
            }
            return body
        }
        override fun getInputStream() = source
        override fun getHeaderField(name: String) = if (name == "X-Device-Token") deviceToken else null
        override fun getResponseCode(): Int {
            requests.add(this)
            return if (url.path == "/device/open") openStatus else outputStatus
        }
    }

    private val endpoint = RemoteTerminal(origin, enrollment, statuses::add, statuses::add, { time }, ::Request)

    @After fun stop() {
        endpoint.close()
        TerminalIO.bind(null)
        relay.close()
    }

    private fun status(expected: BrowserStatus) = assertEquals(expected, statuses.poll(3, TimeUnit.SECONDS))

    private fun request(path: String, auth: String = token): ByteArray {
        val req = checkNotNull(requests.poll(3, TimeUnit.SECONDS))
        assertEquals("$origin/device/$path", req.url.toString())
        assertEquals("POST", req.requestMethod)
        assertFalse(req.instanceFollowRedirects)
        assertFalse(req.useCaches)
        assertEquals(req.length, req.body.size())
        assertTrue(req.getRequestProperty("Authorization") == "Bearer $auth")
        return req.body.toByteArray()
    }

    private fun open() {
        TerminalIO.bind { kind, body -> keys.add(kind to body) }
        assertTrue(TerminalIO.enableWeb(endpoint))
        endpoint.start()
        status(BrowserStatus.PAIR)
        val pin = request("open", enrollment).decodeToString()
        assertTrue(pin.matches(Regex("[0-9]{10}")) && endpoint.code == pin)
    }

    private fun pair() {
        send(7, 1)
        status(BrowserStatus.RECONNECT)
        assertNull(endpoint.code)
    }

    private fun send(kind: Int, value: Byte) {
        relay.write(TerminalFrame.encode(kind, byteArrayOf(value)))
        relay.flush()
    }

    @Test fun acceptsOnlyBareHttpsOriginsWithCanonicalHostAndPort() {
        for (good in listOf(origin, "https://relay-1.example", "https://localhost:65535"))
            assertTrue(good, RemoteTerminal.validOrigin(good))
        for (bad in listOf("http://relay.example", "https://Relay", "https://user@relay", "$origin/",
            "$origin?q", "$origin#", "https://a..b", "https://a.", "https://-relay", "https://a-",
            "https://0x7f000001", "https://127.1", "https://127.0.0.256", "https://01.2.3.4", "https://relay:0",
            "https://relay:84443", "https://relay:081", "https://a%2eb", "https://a\n"))
            assertFalse(bad, RemoteTerminal.validOrigin(bad))
        assertThrows(IllegalArgumentException::class.java) {
            RemoteTerminal(origin, enrollment + "\n", {}, {}, { time }, ::Request)
        }
    }

    @Test fun pairingGatesPtyTrafficAndDetachedOutputContinuesUntilRevocation() {
        open()
        endpoint.output(byteArrayOf(1))
        send(5, 0)
        pair()
        endpoint.output(byteArrayOf(9))
        send(4, 1)
        status(BrowserStatus.CONNECTED)
        assertNull(endpoint.code)
        val size = byteArrayOf(0, 80, 0, 24)
        relay.write(TerminalFrame.encode(2, size))
        send(1, 42)
        assertArrayEquals(size, keys.poll(3, TimeUnit.SECONDS).second)
        assertArrayEquals(byteArrayOf(42), keys.poll(3, TimeUnit.SECONDS).second)
        endpoint.output(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), request("output"))
        send(4, 0)
        status(BrowserStatus.RECONNECT)
        endpoint.output(byteArrayOf(3))
        assertArrayEquals(byteArrayOf(3), request("output"))
        send(4, 1)
        status(BrowserStatus.CONNECTED)
        send(6, 0)
        status(BrowserStatus.OFF)
    }

    @Test fun localStopRevokesOnceAndDropsFurtherOutput() {
        open()
        TerminalIO.disableWeb()
        endpoint.close()
        status(BrowserStatus.OFF)
        assertNull(endpoint.code)
        assertEquals(0, request("close").size)
        endpoint.output(byteArrayOf(1))
        assertTrue(statuses.isEmpty() && requests.isEmpty())
    }

    @Test fun rejectsInputBeforePairing() {
        open()
        send(1, 65)
        status(BrowserStatus.FAILED)
        assertTrue(keys.isEmpty())
    }

    @Test fun rejectsInputAfterDetach() {
        open()
        pair()
        send(4, 1)
        status(BrowserStatus.CONNECTED)
        send(4, 0)
        status(BrowserStatus.RECONNECT)
        send(1, 65)
        status(BrowserStatus.FAILED)
        assertTrue(keys.isEmpty())
    }

    @Test fun rejectsMalformedHeartbeat() {
        open()
        send(5, 1)
        status(BrowserStatus.FAILED)
    }

    @Test fun invalidWindowIsNeverForwarded() {
        open()
        pair()
        send(4, 1)
        status(BrowserStatus.CONNECTED)
        relay.write(TerminalFrame.encode(2, byteArrayOf(0, 80, 0, 0)))
        relay.flush()
        status(BrowserStatus.FAILED)
        assertTrue(keys.isEmpty())
    }

    @Test fun requiresPairSignalBeforeFirstStream() {
        open()
        send(4, 1)
        status(BrowserStatus.FAILED)
    }

    @Test fun rejectsMalformedPairSignal() {
        open()
        send(7, 0)
        status(BrowserStatus.FAILED)
    }

    @Test fun pairSignalRetiresPinBeforeDelayedAttachment() {
        open()
        time = 119999L
        pair()
        time = 150000L
        send(4, 1)
        status(BrowserStatus.CONNECTED)
    }

    @Test fun acceptsInFlightPairSignalDuringGracePeriod() {
        open()
        time = 125000L
        assertNull(endpoint.code)
        pair()
        send(4, 1)
        status(BrowserStatus.CONNECTED)
    }

    @Test fun latePairSignalAfterGracePeriodExpiresEvenWithLiveStream() {
        open()
        time = 130000L
        send(7, 1)
        status(BrowserStatus.EXPIRED)
        assertNull(endpoint.code)
    }

    @Test fun relayCanExpireEarly() {
        open()
        send(6, 1)
        status(BrowserStatus.EXPIRED)
        assertNull(endpoint.code)
    }

    @Test fun failsWithoutFollowingRedirect() {
        openStatus = 307
        endpoint.start()
        status(BrowserStatus.FAILED)
        request("open", enrollment)
        assertTrue(requests.isEmpty())
    }

    @Test fun refusesMalformedDeviceToken() {
        deviceToken = token.drop(1) + "="
        endpoint.start()
        status(BrowserStatus.FAILED)
        assertNull(endpoint.code)
    }

    @Test fun unpairedSessionExpiresEvenWithNoFrames() {
        open()
        time = 130000L
        status(BrowserStatus.EXPIRED)
        assertNull(endpoint.code)
    }

    @Test fun batchesQueuedBurstsByBytesAndPreservesTheirOrder() {
        pauseUpload = true
        open()
        pair()
        send(4, 1)
        status(BrowserStatus.CONNECTED)
        endpoint.output(byteArrayOf(1))
        assertTrue(uploadStarted.await(3, TimeUnit.SECONDS))
        val burst = ByteArray(TerminalFrame.LIMIT * 2 + 91) { it.toByte() }
        for (i in burst.indices step 123) {
            endpoint.output(burst.copyOfRange(i, minOf(burst.size, i + 123)))
        }
        assertTrue(statuses.isEmpty())
        resumeUpload.countDown()
        assertArrayEquals(byteArrayOf(1), request("output"))
        for (i in burst.indices step TerminalFrame.LIMIT) {
            assertArrayEquals(burst.copyOfRange(i, minOf(burst.size, i + TerminalFrame.LIMIT)), request("output"))
        }
    }

    @Test fun boundedOutputFailsClosedWhileUploadIsBlocked() {
        pauseUpload = true
        open()
        pair()
        send(4, 1)
        status(BrowserStatus.CONNECTED)
        endpoint.output(byteArrayOf(1))
        assertTrue(uploadStarted.await(3, TimeUnit.SECONDS))
        val frame = ByteArray(TerminalFrame.LIMIT)
        repeat(64) { endpoint.output(frame) }
        assertTrue(statuses.isEmpty())
        endpoint.output(byteArrayOf(2))
        status(BrowserStatus.FAILED)
        request("close")
        assertTrue(requests.isEmpty())
    }

    @Test fun failedUploadClosesSessionWithoutReplay() {
        outputStatus = 401
        open()
        pair()
        send(4, 1)
        status(BrowserStatus.CONNECTED)
        endpoint.output(byteArrayOf(4))
        status(BrowserStatus.FAILED)
        request("output")
        request("close")
        assertTrue(requests.isEmpty())
    }
}
