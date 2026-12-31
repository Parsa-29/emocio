package dev.emocio

import android.os.SystemClock
import android.util.JsonReader
import android.util.JsonToken
import java.util.Base64
import java.io.DataInputStream
import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** Outbound relay. Pairing fragments are for the separate trusted browser origin. */
internal class SealedTerminal(
    private val id: String,
    private val changed: (BrowserStatus) -> Unit,
    private val ended: (BrowserStatus) -> Unit,
    private val now: () -> Long,
    private val connection: (URL) -> HttpURLConnection,
    private val hosted: HostedRelay? = null,
    private val trustKeys: () -> List<javax.crypto.SecretKey> = { emptyList() },
    private val automatic: Boolean = false,
    labRelay: String = BuildConfig.LAB_RELAY,
    private val managed: Boolean = false,
    val address: String = RelayIdentity.address(id, hosted != null, managed = managed),
    private val serverStatus: () -> ByteArray? = { null },
    private val persistStop: () -> Boolean = { false }
) : WebEndpoint {
    constructor(id: String, changed: (BrowserStatus) -> Unit, ended: (BrowserStatus) -> Unit, hosted: HostedRelay?,
                automatic: Boolean = false, serverStatus: () -> ByteArray? = { null },
                persistStop: () -> Boolean = { false }) :
        this(id, changed, ended, SystemClock::elapsedRealtime, {
            if (BuildConfig.ENROLLMENT_LAB) it.openConnection(Proxy.NO_PROXY) as HttpURLConnection
            else it.openConnection() as HttpsURLConnection
        }, hosted, { TrustedDevices.list().map(TrustedDevices::key) }, automatic,
            managed = BuildConfig.DEVICE_ENROLLMENT, serverStatus = serverStatus, persistStop = persistStop)

    private val trustAllowed = hosted == null || managed

    init {
        require(SealedCrypto.canonical(id, 16) && (!automatic || trustAllowed))
        require(!managed || hosted != null)
    }

    private val origin = when {
        hosted == null -> "https://$labRelay"
        managed && BuildConfig.ENROLLMENT_LAB -> "http://127.0.0.1:19446"
        else -> "https://${HostedRelay.HOST}"
    }

    private enum class Phase { CHALLENGE, REPLAY, READY }

    private class Peer(val client: ByteArray, val crypto: SealedCrypto, val slot: Int) {
        var ack: ByteArray? = null
        var status: ByteArray? = null
        var workspace = false
        var route: ByteArray? = null
        var reply: ByteArray? = null
        var phase = Phase.CHALLENGE
    }

    private val random = SecureRandom()
    private val ticket = ByteArray(32).also(random::nextBytes)
    private val key = ByteArray(32).also(random::nextBytes)
    private val token = AtomicReference<String?>()
    private val active = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    private val started = AtomicBoolean()
    private val stopped = AtomicBoolean()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val lock = ReentrantLock()
    private val available = lock.newCondition()
    private var peer: Peer? = null
    private var paired = false
    private var absolute = Long.MAX_VALUE
    @Volatile private var deadline = Long.MAX_VALUE

    // One bounded byte buffer holds live uploads and the last 128 KiB for authenticated reconnects.
    private val history = ByteArray(1024 * 1024)
    private var written = 0L
    private var cursor = 0L

    // The enrollment is tied to this exact, authenticated QR connection.
    // Clear it on detach, including a reload in the same browser.
    class TrustRequest(val fingerprint: String)

    private class Enrollment(val seed: ByteArray, val expires: Long) {
        val request = TrustRequest(TrustedDevices.fingerprint(seed))
    }
    private var enrollment: Enrollment? = null
    private var approved = false
    private var offer: TrustOffer? = null
    private var pinned: Int? = null

    private fun clearRequest() {
        enrollment?.seed?.fill(0)
        enrollment = null
    }

    val trustRequest: TrustRequest?
        get() = lock.withLock {
            enrollment?.takeIf { !stopped.get() && now() < it.expires }?.request
        }

    // Run Keystore operations on the management worker, never under the PTY lock.
    fun approveTrust(consent: TrustRequest, add: (ByteArray) -> String, remove: (String) -> Unit): Boolean {
        val (current, request) = lock.withLock {
            if (trustRequest !== consent) return false
            val request = checkNotNull(enrollment)
            enrollment = null
            checkNotNull(peer) to request
        }
        try {
            val digest = MessageDigest.getInstance("SHA-256").digest(request.seed)
            val added = add(request.seed)
            lock.withLock {
                if (added == consent.fingerprint && peer === current && !stopped.get() &&
                    now() < minOf(request.expires, deadline)) {
                    approved = true
                    clearRequest()
                    current.ack = digest
                    available.signal()
                    return true
                }
            }
            remove(added)
            return false
        } finally {
            request.seed.fill(0)
        }
    }

    val pairingUrl: String?
        get() = lock.withLock {
            if (automatic || stopped.get() || paired || token.get() == null || now() >= deadline) return null
            "$address#${SealedCrypto.encode(ticket)}.${SealedCrypto.encode(key)}"
        }

    fun start() {
        if (!started.compareAndSet(false, true) || stopped.get()) return
        thread(name = "SealedTerminal-input") {
            try {
                open(retryStaleChallenge = managed && automatic)
            } catch (_: Exception) {
                // Network and authentication errors end this session. Never log payloads or keys.
                finish(BrowserStatus.FAILED)
            }
        }
    }

    private fun open(retryStaleChallenge: Boolean) {
        val digest = MessageDigest.getInstance("SHA-256").digest(ticket)
        val challenge = hosted?.let { challenge() }
        val fresh = if (trustAllowed) {
            val keys = trustKeys()
            if (automatic && managed && keys.isEmpty()) return finish(BrowserStatus.OFF)
            TrustOffer(id, keys)
        } else null
        lock.withLock {
            if (stopped.get()) {
                fresh?.clear()
                return
            }
            offer?.clear()
            offer = fresh
        }
        val payload = if (automatic) {
            // No QR proof at slot zero, even if every saved key has disappeared.
            checkNotNull(fresh).appendTo(byteArrayOf()).also { check(it.size >= 64) }
        } else fresh?.appendTo(digest) ?: digest
        var retry = false
        post(if (automatic) "auto" else "open", null, payload, challenge) { request ->
            val code = request.responseCode
            if (code == 403 && retryStaleChallenge) {
                retry = true
                return@post
            }
            checkOpening(code)
            val secret = requireNotNull(request.getHeaderField("X-Device-Token"))
            check(SealedCrypto.canonical(secret, 32))
            token.set(secret)
            if (stopped.get()) return@post revoke()
            val opened = now()
            absolute = opened + 8 * 3600000L
            deadline = if (automatic) absolute else opened + 120000L
            if (automatic) timer.scheduleWithFixedDelay(::pulse, 12, 12, TimeUnit.SECONDS)
            if (managed) timer.scheduleWithFixedDelay(::sampleStatus, 30, 30, TimeUnit.SECONDS)
            timer.scheduleWithFixedDelay({
                if (live()) lock.withLock {
                    if (enrollment != null && trustRequest == null) clearRequest()
                }
            }, 1, 1, TimeUnit.SECONDS)
            changed(BrowserStatus.PAIR)
            writer.start()
            DataInputStream(request.inputStream.buffered()).use(::read)
        }
        // A relay restart or sleep can invalidate an issued challenge. Retry only the
        // rejected automatic offer, with a fresh nonce and signature, never any input.
        if (retry && live()) open(retryStaleChallenge = false)
    }

    private fun pulse() {
        if (!live()) return
        try {
            post("pulse", checkNotNull(token.get()), byteArrayOf()) { request ->
                if (request.responseCode == 410) {
                    // The input stream carries the authoritative Stop frame.
                    timer.schedule({ finish(BrowserStatus.FAILED) }, 3, TimeUnit.SECONDS)
                } else check(request.responseCode == 204)
            }
        } catch (_: Exception) {
            finish(BrowserStatus.FAILED)
        }
    }

    fun networkLost() {
        if (automatic) finish(BrowserStatus.FAILED)
    }

    private fun live(): Boolean {
        if (now() >= deadline) finish(BrowserStatus.EXPIRED)
        return !stopped.get()
    }

    private fun read(input: DataInputStream) {
        while (live()) {
            val kind = input.readUnsignedByte()
            val length = input.readInt()
            when (kind) {
                4 -> check(length == 16 || length == 1 || (length == 17 && trustAllowed))
                5, 6 -> check(length == 1)
                8 -> check(length in SealedCrypto.OVERHEAD..SealedCrypto.OVERHEAD + TerminalFrame.LIMIT)
                else -> error("Unknown relay frame")
            }
            val bytes = ByteArray(length).also(input::readFully)
            if (!live()) return
            when (kind) {
                4 -> if (length == 17) {
                    val slot = bytes[16].toInt()
                    check(slot in 1..TrustedDevices.LIMIT)
                    attach(bytes.copyOf(16), slot)
                } else if (length == 16) attach(bytes, 0) else {
                    check(bytes[0].toInt() == 0)
                    detach()
                }
                5 -> check(bytes[0].toInt() == 0)
                6 -> {
                    check(bytes[0].toInt() in 0..1)
                    if (bytes[0].toInt() == 0) return finish(BrowserStatus.OFF, remoteStop = true)
                    return finish(BrowserStatus.EXPIRED)
                }
                8 -> receive(bytes)
            }
        }
    }

    private fun attach(client: ByteArray, slot: Int) {
        check(!automatic || slot > 0)
        val challenge = ByteArray(32).also(random::nextBytes)
        val next = lock.withLock {
            check(peer == null && !stopped.get() && (pinned == null || pinned == slot))
            val secret = if (slot == 0) key else checkNotNull(offer).session(slot)
            Peer(client, SealedCrypto(id, secret, client, challenge), slot).also { peer = it }
        }
        upload(next, challenge)
    }

    private fun detach() = lock.withLock {
        val old = checkNotNull(peer)
        peer = null
        clearRequest()
        // Failed or incomplete handshakes never renew the pairing or reconnect window.
        if (old.phase == Phase.READY) {
            deadline = minOf(absolute, now() + 15 * 60000L)
            changed(BrowserStatus.RECONNECT)
        }
    }

    override fun workspaceReply(bytes: ByteArray) {
        lock.withLock {
            val target = peer ?: return
            val route = target.route ?: return
            if (bytes.size <= 16 || !bytes.copyOfRange(0,16).contentEquals(route)) return
            target.route = null
            target.reply = bytes.copyOfRange(16,bytes.size)
            available.signal()
        }
    }

    private fun receive(packet: ByteArray) {
        val current = lock.withLock { checkNotNull(peer) }
        val plain = current.crypto.input.open(packet)
        if (!live()) return
        if (current.phase == Phase.CHALLENGE) {
            check(plain.contentEquals(byteArrayOf(0)))
            return authenticate(current)
        }
        val kind = plain[0].toInt()
        if (kind == 5) {
            try {
                lock.withLock {
                    check(plain.size == 33 && trustAllowed && !stopped.get() && current.slot == 0 &&
                        current.phase == Phase.READY && !approved && trustRequest == null)
                    clearRequest()
                    enrollment = Enrollment(plain.copyOfRange(1, 33), now() + 120000L)
                }
            } finally { plain.fill(0) }
            return
        }
        if (kind == 8) {
            val route = ByteArray(16).also(random::nextBytes)
            lock.withLock {
                check(current === peer && current.phase == Phase.READY && current.workspace &&
                    current.route == null && current.reply == null && plain.size in 2..3073)
                current.route = route
            }
            val request = plain.copyOfRange(1, plain.size)
            val refused = workspaceHeatReply(request, ThermalGuard.level)
            if (refused != null) workspaceReply(route + refused)
            else check(live() && TerminalIO.fromWeb(this, kind, route + request))
            return
        }
        if (kind == 6) {
            check((hosted == null || current.workspace) && current.phase == Phase.READY && plain.size in 42..12041)
        } else check(kind in 1..2 && plain.size > 1)
        if (kind == 2) {
            check(plain.size == 5)
            val size = ByteBuffer.wrap(plain, 1, 4)
            check(size.short.toInt() in 1..1000 && size.short.toInt() in 1..1000)
        }
        check(live() && TerminalIO.fromWeb(this, kind, plain.copyOfRange(1, plain.size)))
    }

    private fun authenticate(current: Peer) {
        val replay = lock.withLock {
            if (!live()) return
            current.phase = Phase.REPLAY
            paired = true
            pinned = current.slot
            ticket.fill(0)
            deadline = absolute
            cursor = written
            val length = minOf(written, 128 * 1024L).toInt()
            copyBytes(written - length, length)
        }
        // The reader owns the handshake. The writer takes over only after replay and ready are sent.
        for (offset in replay.indices step TerminalFrame.LIMIT) {
            val chunk = replay.copyOfRange(offset, minOf(replay.size, offset + TerminalFrame.LIMIT))
            upload(current, current.crypto.output.seal(4, chunk))
        }
        current.workspace = managed && TerminalIO.workspace
        val capabilities = when {
            current.workspace -> byteArrayOf(if (automatic) 23 else 22)
            managed -> byteArrayOf(if (automatic) 7 else 6)
            automatic -> byteArrayOf(1)
            else -> byteArrayOf()
        }
        upload(current, current.crypto.output.seal(0, capabilities))
        lock.withLock {
            if (!live()) return
            current.phase = Phase.READY
            changed(BrowserStatus.CONNECTED)
            available.signal()
        }
        if (managed) sampleStatus()
    }

    // One replaceable sample per authenticated connection. Never copy it into terminal history.
    private fun sampleStatus() {
        val target = lock.withLock { peer?.takeIf { it.phase == Phase.READY } } ?: return
        val sample = runCatching(serverStatus).getOrNull()?.takeIf { it.size in 1..512 } ?: return
        lock.withLock {
            if (peer !== target || stopped.get()) return
            target.status = sample
            available.signal()
        }
    }

    override fun output(bytes: ByteArray) = lock.withLock {
        if (!paired || stopped.get()) return
        val uploading = peer?.let { it.phase != Phase.CHALLENGE } == true
        if (bytes.size !in 1..TerminalFrame.LIMIT || (uploading && written + bytes.size - cursor > history.size)) {
            return finish(BrowserStatus.FAILED)
        }
        val start = (written % history.size).toInt()
        val first = minOf(bytes.size, history.size - start)
        bytes.copyInto(history, start, 0, first)
        bytes.copyInto(history, 0, first)
        written += bytes.size
        available.signal()
    }

    private fun copyBytes(from: Long, length: Int): ByteArray {
        val start = (from % history.size).toInt()
        val first = minOf(length, history.size - start)
        val bytes = ByteArray(length)
        history.copyInto(bytes, 0, start, start + first)
        history.copyInto(bytes, first, 0, length - first)
        return bytes
    }

    private val writer = thread(start = false, name = "SealedTerminal-output") {
        try {
            while (live()) {
                val (current, kind, bytes) = lock.withLock {
                    while (!stopped.get() && (peer?.phase != Phase.READY ||
                            (cursor == written && peer?.ack == null && peer?.status == null && peer?.reply == null))) available.await()
                    if (stopped.get()) return@thread
                    val target = checkNotNull(peer)
                    target.ack?.let {
                        target.ack = null
                        return@withLock Triple(target, 5, it)
                    }
                    target.reply?.let {
                        target.reply = null
                        return@withLock Triple(target, 8, it)
                    }
                    target.status?.let {
                        target.status = null
                        return@withLock Triple(target, 7, it)
                    }
                    val count = minOf(written - cursor, TerminalFrame.LIMIT.toLong()).toInt()
                    val chunk = copyBytes(cursor, count)
                    cursor += count
                    Triple(target, 3, chunk)
                }
                upload(current, current.crypto.output.seal(kind, bytes))
            }
        } catch (_: Exception) {
            finish(BrowserStatus.FAILED)
        }
    }

    private fun upload(current: Peer, bytes: ByteArray) {
        if (!live()) return
        post("output", checkNotNull(token.get()), current.client + bytes) { check(it.responseCode == 204) }
    }

    private fun checkOpening(code: Int) {
        if (managed && automatic && (code == 401 || code == 403)) finish(BrowserStatus.OFF)
        check(code == 200)
    }

    private fun challenge(): String {
        val bytes = ByteArray(43)
        post("challenge", null, byteArrayOf()) { request ->
            checkOpening(request.responseCode)
            DataInputStream(request.inputStream).use {
                it.readFully(bytes)
                check(it.read() == -1)
            }
        }
        return bytes.decodeToString()
    }

    private fun post(path: String, bearer: String?, bytes: ByteArray, challenge: String? = null,
                     receive: (HttpURLConnection) -> Unit) {
        check(CookieHandler.getDefault() == null)
        val request = connection(URL("$origin/d/$id/$path"))
        if (path != "close") active.add(request)
        try {
            if (path != "close" && !live()) return
            request.apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 10000
                readTimeout = if (path == "open" || path == "auto") 25000 else 10000
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Cache-Control", "no-store")
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("Accept-Encoding", "identity")
                if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
                if ((path == "open" || path == "auto") && hosted != null) {
                    val signature = if (managed) {
                        setRequestProperty("X-Device-Protocol", "2")
                        hosted.signOffer(id, requireNotNull(challenge), path, bytes)
                    } else hosted.sign(id, requireNotNull(challenge), bytes)
                    setRequestProperty("X-Device-Challenge", challenge)
                    setRequestProperty("X-Device-Signature", signature)
                }
                outputStream.use {
                    if (path != "close" && !live()) return
                    it.write(bytes)
                }
            }
            receive(request)
        } finally {
            active.remove(request)
            request.disconnect()
        }
    }

    override fun close() = finish(BrowserStatus.OFF)

    private fun finish(status: BrowserStatus, remoteStop: Boolean = false) {
        if (!stopped.compareAndSet(false, true)) return
        timer.shutdownNow()
        writer.interrupt()
        lock.withLock {
            ticket.fill(0)
            key.fill(0)
            clearRequest()
            offer?.clear()
            history.fill(0)
            peer = null
        }
        if (remoteStop && managed && automatic) {
            // The input worker owns /auto. Keep that stream open until the opt-out
            // is durable and /close has answered. Never wait on the UI or PTY lock.
            val saved = runCatching(persistStop).getOrDefault(false)
            ended(status)
            if (saved) revoke() else token.set(null)
            return
        }
        thread(name = "SealedTerminal-stop") {
            // Transient loss must not tell the browser that its owner pressed Stop.
            if (automatic && status == BrowserStatus.OFF) revoke()
            active.forEach { runCatching { it.disconnect() } }
            if (!automatic) revoke() else token.set(null)
        }
        ended(status)
    }

    private fun revoke() {
        val secret = token.getAndSet(null) ?: return
        runCatching { post("close", secret, byteArrayOf()) { it.responseCode } }
    }
}

/** Answer a blocked managed request on its normal reply route. Never inspect interactive input. */
internal fun workspaceHeatReply(request: ByteArray, level: Int): ByteArray? {
    if (level < 2) return null
    // Use the guest protocol's invalid-request sentinel for ambiguous frames.
    val invalid = byteArrayOf(33)
    return try {
        val json = Base64.getUrlDecoder().decode(request).decodeToString(throwOnInvalidSequence = true)
        var id: String? = null
        var op: String? = null
        JsonReader(json.reader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "op" -> {
                        if (op != null || reader.peek() != JsonToken.STRING) return invalid
                        op = reader.nextString()
                    }
                    "id" -> {
                        if (id != null || reader.peek() != JsonToken.STRING) return invalid
                        id = reader.nextString()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) return invalid
        }
        if (op == null || !Regex("[A-Za-z0-9_-]{1,64}").matches(id.orEmpty())) return invalid
        if (op != "start") return null
        val error = """{"id":"$id","ok":false,"error":"Cooling down. Wait before starting new jobs."}"""
        Base64.getUrlEncoder().withoutPadding().encode(error.toByteArray())
    } catch (_: java.io.IOException) {
        invalid
    } catch (_: IllegalArgumentException) {
        invalid
    } catch (_: IllegalStateException) {
        invalid
    }
}
