package dev.emocio

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.DataOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.URL
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

class SealedTerminalTest {
    private val id = SealedCrypto.encode(ByteArray(16) { 1 })
    private val token = SealedCrypto.encode(ByteArray(32) { 7 })
    private val requests = LinkedBlockingQueue<Request>()
    private val states = LinkedBlockingQueue<BrowserStatus>()
    private val keys = LinkedBlockingQueue<Pair<Int, ByteArray>>()
    private val source = PipedInputStream(32768)
    private val relay = DataOutputStream(PipedOutputStream(source))
    private val waiting = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    @Volatile private var stallUpload = false
    private var challenge = SealedCrypto.encode(ByteArray(32) { 3 })
    private var challengeStatus = 200
    private var openStatus = 200
    private var expireFirstChallenge = false
    private var persistStop: () -> Boolean = { error("unexpected managed Stop") }
    private val streamClosed = CountDownLatch(1)
    private var deviceToken = token
    @Volatile private var time = 0L

    private inner class Request(url: URL) : HttpsURLConnection(url) {
        val body = ByteArrayOutputStream()
        val length get() = fixedContentLength
        override fun connect() {}
        override fun disconnect() {
            if (url.path.endsWith("/open")) source.close()
            if (url.path.endsWith("/auto")) streamClosed.countDown()
        }
        override fun usingProxy() = false
        override fun getCipherSuite() = error("unused")
        override fun getLocalCertificates() = error("unused")
        override fun getServerCertificates() = error("unused")
        override fun getOutputStream(): ByteArrayOutputStream {
            if (stallUpload && url.path.endsWith("/output")) {
                waiting.countDown()
                try { resume.await(3, TimeUnit.SECONDS) }
                catch (_: InterruptedException) { /* Model cancellation while connecting. */ }
            }
            return body
        }
        override fun getInputStream(): InputStream = if (url.path.endsWith("/challenge"))
            ByteArrayInputStream(challenge.toByteArray()) else source
        override fun getHeaderField(name: String) = if (name == "X-Device-Token") deviceToken else null
        override fun getResponseCode(): Int {
            requests.add(this)
            return when {
                url.path.endsWith("/challenge") -> challengeStatus
                url.path.endsWith("/auto") && expireFirstChallenge -> {
                    expireFirstChallenge = false
                    challenge = SealedCrypto.encode(ByteArray(32) { 8 })
                    403
                }
                url.path.endsWith("/open") || url.path.endsWith("/auto") -> openStatus
                else -> 204
            }
        }
    }

    private var endpoint = SealedTerminal(id, states::add, states::add, { time }, ::Request, labRelay = "10.0.2.2:19443",
            address = "https://127.0.0.1:19444/d/$id")
    private lateinit var key: ByteArray

    @After fun stop() {
        endpoint.close()
        resume.countDown()
        TerminalIO.bind(null)
        relay.close()
    }

    private fun state(expected: BrowserStatus) = assertEquals(expected, states.poll(2, TimeUnit.SECONDS))

    private fun request(path: String): ByteArray {
        val req = checkNotNull(requests.poll(2, TimeUnit.SECONDS))
        assertTrue(req.url.toString() == "https://10.0.2.2:19443/d/$id/$path")
        assertEquals("POST", req.requestMethod)
        assertFalse(req.instanceFollowRedirects || req.useCaches)
        assertNull(req.getRequestProperty("Cookie"))
        assertTrue(req.getRequestProperty("Authorization") == if (path == "open" || path == "auto") null else "Bearer $token")
        assertEquals(req.length, req.body.size())
        return req.body.toByteArray()
    }

    private fun open() {
        TerminalIO.bind { kind, bytes -> keys.add(kind to bytes) }
        assertTrue(TerminalIO.enableWeb(endpoint))
        assertNull(endpoint.pairingUrl)
        endpoint.start()
        state(BrowserStatus.PAIR)
        val url = checkNotNull(endpoint.pairingUrl)
        assertTrue(url.substringBefore('#') == "https://127.0.0.1:19444/d/$id")
        val parts = url.substringAfter('#').split('.')
        assertTrue(parts.size == 2 && parts.all { SealedCrypto.canonical(it, 32) } && parts[0] != parts[1])
        val ticket = Base64.getUrlDecoder().decode(parts[0])
        key = Base64.getUrlDecoder().decode(parts[1])
        assertTrue(request("open").contentEquals(MessageDigest.getInstance("SHA-256").digest(ticket)))
    }

    private fun send(kind: Int, bytes: ByteArray) {
        relay.writeByte(kind)
        relay.writeInt(bytes.size)
        relay.write(bytes)
        relay.flush()
    }

    private inner class Browser(index: Byte = 3, slot: Int = 0) {
        private val client = ByteArray(16) { index }
        val crypto: SealedCrypto

        init {
            send(4, if (slot == 0) client else client + slot.toByte())
            val challenge = receive()
            assertEquals(32, challenge.size)
            crypto = SealedCrypto(id, key, client, challenge)
        }

        fun receive(): ByteArray {
            val body = request("output")
            assertArrayEquals(client, body.copyOfRange(0, 16))
            return body.copyOfRange(16, body.size)
        }

        fun prove() = send(8, crypto.input.seal(0))

        fun ready() {
            assertArrayEquals(byteArrayOf(0), crypto.output.open(receive()))
            state(BrowserStatus.CONNECTED)
            assertNull(endpoint.pairingUrl)
        }

        fun detach() {
            send(4, byteArrayOf(0))
            state(BrowserStatus.RECONNECT)
        }
    }


    @Test fun transferRemainsASeparateFrameAndCannotBecomeShellInput() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        val block = ByteArray(41) { 8 }
        send(8, browser.crypto.input.seal(6, block))
        val received = checkNotNull(keys.poll(2, TimeUnit.SECONDS))
        assertEquals(6, received.first)
        assertArrayEquals(block, received.second)
        assertTrue(keys.isEmpty())
    }

    private val seed = ByteArray(32) { 7 }

    @Test fun enrollmentRequiresLocalApprovalAndNeverEntersTerminalOrReplay() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        send(8, browser.crypto.input.seal(5, seed))
        send(8, browser.crypto.input.seal(1, byteArrayOf(33)))
        assertArrayEquals(byteArrayOf(33), keys.poll(2, TimeUnit.SECONDS)?.second)
        val fingerprint = TrustedDevices.fingerprint(seed)
        val request = checkNotNull(endpoint.trustRequest)
        assertEquals(fingerprint, request.fingerprint)
        assertFalse(endpoint.approveTrust(SealedTerminal.TrustRequest(fingerprint), { error("stale") }, {}))
        assertTrue(endpoint.approveTrust(request, { assertArrayEquals(seed, it); fingerprint }, {}))
        assertArrayEquals(byteArrayOf(5) + MessageDigest.getInstance("SHA-256").digest(seed),
            browser.crypto.output.open(browser.receive()))
        assertNull(endpoint.trustRequest)
        browser.detach()
        Browser(4).apply { prove(); ready() }
    }

    @Test fun enrollmentExpiresOnTimeoutOrDetach() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        for (timeOut in listOf(true, false)) {
            send(8, browser.crypto.input.seal(5, seed))
            send(8, browser.crypto.input.seal(1, byteArrayOf(33)))
            assertNotNull(keys.poll(2, TimeUnit.SECONDS))
            val request = checkNotNull(endpoint.trustRequest)
            if (timeOut) time += 120001 else browser.detach()
            assertNull(endpoint.trustRequest)
            assertFalse(endpoint.approveTrust(request, { error("stale") }, {}))
        }
    }

    @Test fun approvalThatLosesItsPeerDuringKeyImportIsRolledBack() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        send(8, browser.crypto.input.seal(5, seed))
        send(8, browser.crypto.input.seal(1, byteArrayOf(33)))
        assertNotNull(keys.poll(2, TimeUnit.SECONDS))
        val request = checkNotNull(endpoint.trustRequest)
        var removed: String? = null
        assertFalse(endpoint.approveTrust(request, {
            browser.detach()
            request.fingerprint
        }, { removed = it }))
        assertEquals(request.fingerprint, removed)
        assertNull(endpoint.trustRequest)
    }

    @Test fun trustedSessionPinsTheFirstProvenSlotAndDoesNotShareReplay() {
        val master = javax.crypto.spec.SecretKeySpec(seed, "HmacSHA256")
        endpoint = SealedTerminal(id, states::add, states::add, { time }, ::Request, labRelay = "10.0.2.2:19443",
            address = "https://127.0.0.1:19444/d/$id", trustKeys = { listOf(master) })
        endpoint.start()
        state(BrowserStatus.PAIR)
        val offer = request("open")
        assertEquals(96, offer.size)
        val nonce = SealedCrypto.encode(offer.copyOfRange(32, 64))
        fun sign(label: String) = javax.crypto.Mac.getInstance("HmacSHA256").run {
            init(master)
            doFinal("Emocio/trust/v1/$id/$nonce/$label".toByteArray())
        }
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(sign("ticket")), offer.copyOfRange(64, 96))
        key = sign("key")
        val browser = Browser(slot = 1)
        browser.prove()
        browser.ready()
        browser.detach()
        send(4, ByteArray(16))
        state(BrowserStatus.FAILED)
    }

    private val trustedKey = javax.crypto.spec.SecretKeySpec(ByteArray(32) { 9 }, "HmacSHA256")

    private fun automated(keys: List<javax.crypto.SecretKey> = listOf(trustedKey)) {
        endpoint = SealedTerminal(id, states::add, states::add, { time }, ::Request, labRelay = "10.0.2.2:19443",
            address = "https://127.0.0.1:19444/d/$id",
            trustKeys = { keys }, automatic = true)
        endpoint.start()
    }

    @Test fun unattendedOfferRequiresTrustAndRefusesQrSlot() {
        automated()
        state(BrowserStatus.PAIR)
        assertNull(endpoint.pairingUrl)
        assertEquals(64, request("auto").size)
        send(4, ByteArray(16))
        state(BrowserStatus.FAILED)
    }

    @Test fun unattendedModeNeverFallsBackToAnOpenPairing() {
        automated(emptyList())
        state(BrowserStatus.FAILED)
        assertNull(endpoint.pairingUrl)
        assertTrue(requests.isEmpty())
    }

    @Test fun automaticReadyIsAuthenticatedAndCanWaitForTrustedBrowserPastQrDeadline() {
        automated()
        state(BrowserStatus.PAIR)
        val bytes = request("auto")
        val nonce = SealedCrypto.encode(bytes.copyOfRange(0, 32))
        key = javax.crypto.Mac.getInstance("HmacSHA256").run {
            init(trustedKey)
            doFinal("Emocio/trust/v1/$id/$nonce/key".toByteArray())
        }
        time += 180000
        val browser = Browser(slot = 1)
        browser.prove()
        assertArrayEquals(byteArrayOf(0, 1), browser.crypto.output.open(browser.receive()))
        state(BrowserStatus.CONNECTED)
        send(6, byteArrayOf(0))
        state(BrowserStatus.OFF)
    }

    private val relayHost = if (BuildConfig.PRODUCTION_RELAY) "relay.emocio.dev" else "emocio-relay.example.invalid"
    private val browserHost = if (BuildConfig.PRODUCTION_RELAY) "app.emocio.dev" else "emocio.example.invalid"

    private fun startHosted(managed: Boolean = false, automatic: Boolean = false): Request {
        val signer = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        hostedPublicKey = signer.public
        endpoint = SealedTerminal(id, states::add, states::add, { time }, ::Request, HostedRelay(signer.private),
            trustKeys = { listOf(trustedKey) }, automatic = automatic, managed = managed,
            serverStatus = { """{"time":42}""".toByteArray() }, persistStop = persistStop)
        endpoint.start()
        val req = checkNotNull(requests.poll(2, TimeUnit.SECONDS))
        val origin = if (managed && BuildConfig.ENROLLMENT_LAB) "http://127.0.0.1:19446" else "https://$relayHost"
        assertEquals("$origin/d/$id/challenge", req.url.toString())
        assertEquals("POST", req.requestMethod)
        assertEquals(0, req.length)
        assertFalse(req.instanceFollowRedirects || req.useCaches)
        assertNull(req.getRequestProperty("Origin"))
        assertNull(req.getRequestProperty("Authorization"))
        assertNull(req.getRequestProperty("X-Device-Signature"))
        return req
    }

    private lateinit var hostedPublicKey: java.security.PublicKey

    private fun managedOffer(automatic: Boolean): ByteArray {
        startHosted(managed = true, automatic = automatic)
        state(BrowserStatus.PAIR)
        val open = checkNotNull(requests.poll(2, TimeUnit.SECONDS))
        val path = if (automatic) "auto" else "open"
        val body = open.body.toByteArray()
        assertEquals(if (automatic) 64 else 96, body.size)
        assertTrue(open.url.path == "/d/$id/$path")
        assertEquals(challenge, open.getRequestProperty("X-Device-Challenge"))
        assertEquals("2", open.getRequestProperty("X-Device-Protocol"))
        val signature = Base64.getUrlDecoder().decode(open.getRequestProperty("X-Device-Signature"))
        val digest = MessageDigest.getInstance("SHA-256").digest(body)
        val fields = listOf("Emocio/open/v2", "relay.emocio.dev", id, challenge, path, SealedCrypto.encode(digest))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(hostedPublicKey)
        verifier.update(fields.joinToString("\n").toByteArray())
        assertTrue(verifier.verify(signature))
        return body
    }

    @Test fun managedAutomaticOfferSignsEverySlotAndRejectsQr() {
        managedOffer(true)
        assertNull(endpoint.pairingUrl)
        send(4, ByteArray(16))
        state(BrowserStatus.FAILED)
    }

    @Test fun permanentVmExitClosesAutomaticOfferWithTheDeviceToken() {
        managedOffer(true)
        TerminalIO.bind { _, _ -> }
        assertTrue(TerminalIO.enableWeb(endpoint))
        TerminalIO.bind(null)
        state(BrowserStatus.OFF)
        val close = checkNotNull(requests.poll(2, TimeUnit.SECONDS))
        assertTrue(close.url.path == "/d/$id/close")
        assertTrue(close.getRequestProperty("Authorization") == "Bearer $token")
    }

    @Test fun recoveryDetachesAnAutomaticOfferWithoutSendingStop() {
        managedOffer(true)
        TerminalIO.bind { _, _ -> }
        assertTrue(TerminalIO.enableWeb(endpoint))
        endpoint.networkLost()
        TerminalIO.bind(null)
        state(BrowserStatus.FAILED)
        assertNull(requests.poll(200, TimeUnit.MILLISECONDS))
    }

    @Test fun automaticOfferRetriesOnceWithFreshAuthorizationAndNonce() {
        val original = challenge
        expireFirstChallenge = true
        startHosted(managed = true, automatic = true)
        state(BrowserStatus.PAIR)
        val first = requests.remove()
        assertEquals(original, first.getRequestProperty("X-Device-Challenge"))
        assertEquals("/d/$id/challenge", requests.remove().url.path)
        val retry = requests.remove()
        assertEquals("/d/$id/auto", retry.url.path)
        assertNotEquals(original, retry.getRequestProperty("X-Device-Challenge"))
        assertEquals(challenge, retry.getRequestProperty("X-Device-Challenge"))
        assertFalse(first.body.toByteArray().contentEquals(retry.body.toByteArray()))
        assertNull(endpoint.pairingUrl)
    }

    @Test fun repeatedAutomaticAuthorizationDenialStopsAfterOneRetry() {
        openStatus = 403
        startHosted(managed = true, automatic = true)
        state(BrowserStatus.OFF)
        assertEquals(listOf("auto", "challenge", "auto"), requests.map { it.url.path.substringAfterLast('/') })
    }

    @Test fun browserStopKeepsStreamOpenUntilDurableOptOutThenAcknowledges() {
        persistStop = {
            waiting.countDown()
            resume.await(3, TimeUnit.SECONDS)
        }
        managedOffer(true)
        send(6, byteArrayOf(0))
        assertTrue(waiting.await(2, TimeUnit.SECONDS))
        assertTrue(requests.isEmpty())
        assertEquals(1L, streamClosed.count)
        resume.countDown()
        state(BrowserStatus.OFF)
        assertTrue(streamClosed.await(2, TimeUnit.SECONDS))
        assertEquals("/d/$id/close", requests.remove().url.path)
        assertTrue(requests.isEmpty())
    }

    @Test fun failedDurableOptOutDoesNotConfirmBrowserStop() {
        persistStop = { false }
        managedOffer(true)
        send(6, byteArrayOf(0))
        state(BrowserStatus.OFF)
        assertTrue(streamClosed.await(2, TimeUnit.SECONDS))
        assertTrue(requests.isEmpty())
    }

    @Test fun managedAuthorizationFailureCancelsAutomaticReconnect() {
        challengeStatus = 403
        startHosted(managed = true, automatic = true)
        state(BrowserStatus.OFF)
        assertTrue(requests.isEmpty())
    }

    @Test fun managedStatusIsEncryptedAfterAuthenticationAndUploadsRemainDisabled() {
        TerminalIO.bind { kind, bytes -> keys.add(kind to bytes) }
        managedOffer(false)
        assertTrue(TerminalIO.enableWeb(endpoint))
        key = Base64.getUrlDecoder().decode(checkNotNull(endpoint.pairingUrl).substringAfterLast('.'))
        val client = ByteArray(16)
        fun receive(): ByteArray {
            val out = checkNotNull(requests.poll(2, TimeUnit.SECONDS))
            assertTrue(out.url.path == "/d/$id/output")
            return out.body.toByteArray().drop(16).toByteArray()
        }
        send(4, client)
        val browser = SealedCrypto(id, key, client, receive())
        assertTrue(requests.isEmpty())
        send(8, browser.input.seal(0))
        state(BrowserStatus.CONNECTED)
        assertArrayEquals(byteArrayOf(0, 6), browser.output.open(receive()))
        assertArrayEquals(byteArrayOf(7) + """{"time":42}""".toByteArray(), browser.output.open(receive()))
        send(8, browser.input.seal(5, seed))
        send(8, browser.input.seal(1, byteArrayOf(33)))
        assertNotNull(keys.poll(2, TimeUnit.SECONDS))
        assertNotNull(endpoint.trustRequest)
        send(8, browser.input.seal(6, ByteArray(41)))
        state(BrowserStatus.FAILED)
        assertTrue(keys.isEmpty())
    }

    @Test fun hostedOpenSignsTheTicketDigestAndFreshChallengeForTheRelayOnly() {
        startHosted()
        state(BrowserStatus.PAIR)
        val open = checkNotNull(requests.poll(2, TimeUnit.SECONDS))
        assertEquals("https://$relayHost/d/$id/open", open.url.toString())
        assertFalse(open.instanceFollowRedirects || open.useCaches)
        assertNull(open.getRequestProperty("Authorization"))
        assertNull(open.getRequestProperty("Origin"))
        assertTrue(open.getRequestProperty("X-Device-Challenge") == challenge)
        val encoded = checkNotNull(open.getRequestProperty("X-Device-Signature"))
        val signature = Base64.getUrlDecoder().decode(encoded)
        assertTrue(encoded == SealedCrypto.encode(signature))
        val body = open.body.toByteArray()
        val url = checkNotNull(endpoint.pairingUrl)
        assertTrue(url.substringBefore('#') == "https://$browserHost/d/$id")
        val ticket = Base64.getUrlDecoder().decode(url.substringAfter('#').substringBefore('.'))
        assertTrue(body.contentEquals(MessageDigest.getInstance("SHA-256").digest(ticket)))
        val fields = listOf("Emocio/open/v1", relayHost, id, challenge, SealedCrypto.encode(body))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(hostedPublicKey)
        verifier.update(fields.joinToString("\n").toByteArray())
        assertTrue(verifier.verify(signature))
        endpoint.close()
        state(BrowserStatus.OFF)
        val close = checkNotNull(requests.poll(2, TimeUnit.SECONDS))
        assertEquals("https://$relayHost/d/$id/close", close.url.toString())
        assertNull(close.getRequestProperty("X-Device-Challenge"))
        assertNull(close.getRequestProperty("X-Device-Signature"))
        assertTrue(close.getRequestProperty("Authorization") == "Bearer $token")
    }

    @Test fun hostedRelayRejectsNonCanonicalChallengesBeforeSigning() {
        challenge = "a".repeat(43)
        startHosted()
        state(BrowserStatus.FAILED)
        assertNull(endpoint.pairingUrl)
        assertTrue(requests.isEmpty())
    }

    @Test fun hostedRelayRejectsTrailingChallengeDataAndNeverFallsBack() {
        challenge += "\n"
        startHosted()
        state(BrowserStatus.FAILED)
        assertTrue(requests.isEmpty())
    }

    @Test fun hostedRelayRejectsChallengeRedirects() {
        challengeStatus = 307
        startHosted()
        state(BrowserStatus.FAILED)
        assertTrue(requests.isEmpty())
    }

    @Test fun requiresProofAndEncryptsTrafficInBothDirections() {
        open()
        endpoint.output(byteArrayOf(1))
        send(5, byteArrayOf(0))
        val browser = Browser()
        endpoint.output(byteArrayOf(2))
        assertNotNull(endpoint.pairingUrl)
        browser.prove()
        browser.ready()
        endpoint.output(byteArrayOf(3, 4))
        assertArrayEquals(byteArrayOf(3, 3, 4), browser.crypto.output.open(browser.receive()))
        val size = byteArrayOf(0, 80, 0, 24)
        send(8, browser.crypto.input.seal(2, size))
        val resize = keys.poll(2, TimeUnit.SECONDS)
        assertEquals(2, resize.first)
        assertArrayEquals(size, resize.second)
        val paste = ByteArray(TerminalFrame.LIMIT) { it.toByte() }
        send(8, browser.crypto.input.seal(1, paste))
        assertArrayEquals(paste, keys.poll(2, TimeUnit.SECONDS).second)
        send(6, byteArrayOf(0))
        state(BrowserStatus.OFF)
    }

    @Test fun reconnectRekeysAndReplaysOnlyRecentAuthenticatedHistoryBeforeReady() {
        open()
        endpoint.output(byteArrayOf(99))
        val old = Browser()
        old.prove()
        old.ready()
        endpoint.output(byteArrayOf(7))
        assertArrayEquals(byteArrayOf(3, 7), old.crypto.output.open(old.receive()))
        old.detach()
        val bytes = ByteArray(8 * TerminalFrame.LIMIT + 77) { it.toByte() }
        bytes.asList().chunked(7000).forEach { endpoint.output(it.toByteArray()) }
        val next = Browser(4)
        next.prove()
        val replay = ByteArrayOutputStream()
        repeat(8) {
            val plain = next.crypto.output.open(next.receive())
            assertEquals(4, plain.first().toInt())
            replay.write(plain, 1, plain.size - 1)
        }
        assertArrayEquals(bytes.copyOfRange(77, bytes.size), replay.toByteArray())
        next.ready()
        send(8, old.crypto.input.seal(1, byteArrayOf(1)))
        state(BrowserStatus.FAILED)
        assertTrue(keys.isEmpty())
    }

    @Test fun replaysWrappedHistoryUntilAbsoluteDeadlineEvenIfReconnectIsAwaitingProof() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        time = 8 * 3600000L - 100000L
        browser.detach()
        val next = Browser(4)
        repeat(64) { endpoint.output(ByteArray(TerminalFrame.LIMIT) { 42 }) }
        endpoint.output(byteArrayOf(99))
        next.prove()
        val replay = ByteArrayOutputStream()
        repeat(8) {
            val plain = next.crypto.output.open(next.receive())
            assertEquals(4, plain.first().toInt())
            replay.write(plain, 1, plain.size - 1)
        }
        assertArrayEquals(ByteArray(128 * 1024 - 1) { 42 } + 99, replay.toByteArray())
        next.ready()
    }

    @Test fun stalledUploadIsBoundedAndNeverResumesAfterFailure() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        stallUpload = true
        endpoint.output(byteArrayOf(4))
        assertTrue(waiting.await(2, TimeUnit.SECONDS))
        repeat(64) { endpoint.output(ByteArray(TerminalFrame.LIMIT)) }
        assertTrue(states.isEmpty())
        endpoint.output(byteArrayOf(1))
        state(BrowserStatus.FAILED)
        request("close")
        assertTrue(requests.isEmpty())
    }

    @Test fun commandCannotStandInForProof() {
        open()
        val browser = Browser()
        send(8, browser.crypto.input.seal(1, byteArrayOf(5)))
        state(BrowserStatus.FAILED)
        assertTrue(keys.isEmpty())
        assertNull(endpoint.pairingUrl)
    }

    @Test fun badProofClosesAccessWithoutRevealingHistory() {
        open()
        val browser = Browser()
        val packet = browser.crypto.input.seal(0)
        packet[packet.lastIndex]++
        send(8, packet)
        state(BrowserStatus.FAILED)
        request("close")
        assertTrue(keys.isEmpty() && requests.isEmpty())
    }

    @Test fun rejectsInvalidDimensionsAfterAuthentication() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        send(8, browser.crypto.input.seal(2, byteArrayOf(0, 80, 4, 0)))
        state(BrowserStatus.FAILED)
        assertTrue(keys.isEmpty())
    }

    @Test fun pairingExpiresUntilSuccessfulProof() {
        open()
        val browser = Browser()
        time = 120000L
        browser.prove()
        state(BrowserStatus.EXPIRED)
        assertNull(endpoint.pairingUrl)
        request("close")
    }

    @Test fun reopeningUnverifiedStreamDoesNotExtendDetachedDeadline() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        browser.detach()
        time = 899999L
        val next = Browser(4)
        time++
        next.prove()
        state(BrowserStatus.EXPIRED)
        request("close")
    }

    @Test fun independentAbsoluteDeadlineEvenWithConnectedBrowser() {
        open()
        val browser = Browser()
        browser.prove()
        browser.ready()
        time = 8 * 3600000L
        state(BrowserStatus.EXPIRED)
        request("close")
    }

    @Test fun localDisableClosesOnceAndErasesPairingUrl() {
        open()
        TerminalIO.disableWeb()
        endpoint.close()
        state(BrowserStatus.OFF)
        assertNull(endpoint.pairingUrl)
        assertEquals(0, request("close").size)
        assertTrue(states.isEmpty() && requests.isEmpty())
    }

    @Test fun ignoresRedirectAndDoesNotRetry() {
        openStatus = 307
        endpoint.start()
        state(BrowserStatus.FAILED)
        request("open")
        assertNull(endpoint.pairingUrl)
        assertTrue(requests.isEmpty())
    }

    @Test fun rejectsNonCanonicalDeviceToken() {
        deviceToken = "a".repeat(43)
        endpoint.start()
        state(BrowserStatus.FAILED)
        request("open")
        assertNull(endpoint.pairingUrl)
    }
}
