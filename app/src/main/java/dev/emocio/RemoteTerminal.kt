package dev.emocio

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** One outbound session with a trusted HTTPS gateway. No listener, stored credentials or retries. */
internal class RemoteTerminal(
    val origin: String,
    enrollment: String,
    private val changed: (BrowserStatus) -> Unit,
    private val ended: (BrowserStatus) -> Unit,
    private val now: () -> Long,
    private val connection: (URL) -> HttpsURLConnection
) : WebEndpoint {
    constructor(origin: String, enrollment: String, changed: (BrowserStatus) -> Unit, ended: (BrowserStatus) -> Unit) :
        this(origin, enrollment, changed, ended, SystemClock::elapsedRealtime, { it.openConnection() as HttpsURLConnection })

    companion object {
        private val address = Regex("https://([a-z0-9.-]{1,253})(?::([1-9][0-9]{0,4}))?")
        private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val numericSuffix = Regex("(?:[0-9]+|0x[0-9a-f]*)")
        private val tokenFormat = Regex("[A-Za-z0-9_-]{43}")

        fun validOrigin(text: String): Boolean {
            val (host, port) = address.matchEntire(text)?.destructured ?: return false
            if (port.isNotEmpty() && port.toInt() > 65535) return false
            val labels = host.split('.')
            if (!labels.all(label::matches)) return false
            if (!numericSuffix.matches(labels.last())) return true
            // Exclude abbreviated, octal and out-of-range IPv4 addresses.
            return labels.size == 4 && labels.all {
                it.toIntOrNull() in 0..255 && (it.length == 1 || it.first() != '0')
            }
        }
    }

    init {
        require(validOrigin(origin) && enrollment.matches(Regex("[0-9]{12}")))
    }

    private val pairing = WebPairing(now)
    val code get() = pairing.code
    private val ticket = AtomicReference<String?>(enrollment)
    private val device = AtomicReference<String?>()
    private val stopped = AtomicBoolean()
    private val active = ConcurrentHashMap.newKeySet<HttpsURLConnection>()
    private val pending = OutputQueue()
    private var pairDeadline = Long.MAX_VALUE
    @Volatile private var paired = false
    @Volatile private var sharing = false
    private var attached = false // Reader thread only.

    fun start() {
        val secret = ticket.getAndSet(null) ?: return
        thread(name = "RemoteTerminal-input") {
            try {
                val pin = code ?: return@thread finish(BrowserStatus.EXPIRED)
                post("open", secret, pin.toByteArray()) { request ->
                    check(request.responseCode == 200)
                    val token = requireNotNull(request.getHeaderField("X-Device-Token"))
                    check(tokenFormat.matches(token))
                    device.set(token)
                    if (stopped.get()) return@post revoke()
                    // The gateway enforces 120s. Allow an in-flight success to arrive after PIN expiry.
                    pairDeadline = now() + 130000L
                    changed(BrowserStatus.PAIR)
                    writer.start()
                    DataInputStream(request.inputStream.buffered()).use(::read)
                }
            } catch (_: Exception) {
                // Do not log network errors, credentials or terminal data.
                finish(BrowserStatus.FAILED)
            }
        }
    }

    private fun read(input: DataInputStream) {
        while (!stopped.get()) {
            val kind = input.readUnsignedByte()
            if (kind == 1 || kind == 2) {
                check(attached)
                val (_, bytes) = TerminalFrame.readClient(input, kind)
                check(!stopped.get() && TerminalIO.fromWeb(this, kind, bytes))
                continue
            }
            check(kind in 4..7 && input.readInt() == 1)
            val value = input.readUnsignedByte()
            check(value in 0..1)
            if (stopped.get()) return
            when (kind) {
                4 -> {
                    check(paired && (value == 1 || sharing))
                    attached = value == 1
                    if (attached) sharing = true
                    changed(if (attached) BrowserStatus.CONNECTED else BrowserStatus.RECONNECT)
                }
                5 -> check(value == 0)
                6 -> return finish(if (value == 0) BrowserStatus.OFF else BrowserStatus.EXPIRED)
                7 -> {
                    check(!paired && value == 1)
                    if (now() >= pairDeadline) return finish(BrowserStatus.EXPIRED)
                    paired = true
                    pairing.revoke()
                    changed(BrowserStatus.RECONNECT)
                }
            }
        }
    }

    override fun output(bytes: ByteArray) {
        if (!sharing || stopped.get()) return
        if (bytes.size !in 1..TerminalFrame.LIMIT || !pending.offer(bytes)) finish(BrowserStatus.FAILED)
    }

    /** Up to 1 MiB in 16 KiB uploads. Fill the tail first, even for single-character PTY writes. */
    private class OutputQueue {
        private val lock = ReentrantLock()
        private val ready = lock.newCondition()
        private val chunks = ArrayDeque<ByteArrayOutputStream>()

        fun offer(bytes: ByteArray): Boolean = lock.withLock {
            val tail = chunks.lastOrNull()
            val space = if (tail == null) 0 else TerminalFrame.LIMIT - tail.size()
            if (chunks.size == 64 && bytes.size > space) return false
            val count = minOf(space, bytes.size)
            tail?.write(bytes, 0, count)
            if (count < bytes.size) {
                val next = ByteArrayOutputStream(bytes.size - count)
                next.write(bytes, count, bytes.size - count)
                chunks.addLast(next)
                ready.signal()
            }
            true
        }

        fun poll(): ByteArray? = lock.withLock {
            if (chunks.isEmpty()) ready.await(1, TimeUnit.SECONDS)
            chunks.removeFirstOrNull()?.toByteArray()
        }

        fun clear() = lock.withLock { chunks.clear() }
    }

    private val writer = thread(start = false, name = "RemoteTerminal-output") {
        try {
            while (!stopped.get()) {
                if (now() >= pairDeadline && !paired) return@thread finish(BrowserStatus.EXPIRED)
                val bytes = pending.poll() ?: continue
                val token = device.get() ?: break
                post("output", token, bytes) { check(it.responseCode == 204) }
            }
        } catch (_: Exception) {
            finish(BrowserStatus.FAILED)
        }
    }

    private fun post(path: String, secret: String, bytes: ByteArray, receive: (HttpsURLConnection) -> Unit) {
        val request = connection(URL("$origin/device/$path"))
        if (path != "close") active.add(request)
        try {
            if (path != "close" && stopped.get()) return
            request.apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 10000
                readTimeout = if (path == "open") 25000 else 10000
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Cache-Control", "no-store")
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("Authorization", "Bearer $secret")
                outputStream.use {
                    // Opening the stream may block through a local Stop.
                    if (path != "close" && stopped.get()) return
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

    private fun finish(status: BrowserStatus) {
        if (!stopped.compareAndSet(false, true)) return
        ticket.set(null)
        pairing.revoke()
        pending.clear()
        writer.interrupt()
        // TerminalIO may hold its monitor on the main thread. Network shutdown must never wait here.
        thread(name = "RemoteTerminal-stop") {
            active.forEach { runCatching { it.disconnect() } }
            revoke()
        }
        ended(status)
    }

    private fun revoke() {
        val token = device.getAndSet(null) ?: return
        runCatching { post("close", token, byteArrayOf()) { it.responseCode } }
    }
}
