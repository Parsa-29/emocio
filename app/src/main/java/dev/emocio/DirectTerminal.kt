package dev.emocio

import android.content.res.AssetManager
import android.os.SystemClock
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

enum class BrowserStatus { OFF, STARTING, PAIR, CONNECTED, RECONNECT, FAILED, EXPIRED }

/** The browser and the native activity share the same PTY, exclusively. No shell on the host. */
internal class DirectTerminal(
    private val assets: AssetManager,
    private val changed: (BrowserStatus) -> Unit,
    private val ended: (BrowserStatus) -> Unit
) : WebEndpoint {
    private val pairing = WebPairing(SystemClock::elapsedRealtime)
    val code get() = pairing.code
    private val workers = ThreadPoolExecutor(0, 12, 10L, TimeUnit.SECONDS, SynchronousQueue())
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val stopped = AtomicBoolean()
    private val listeners = ConcurrentHashMap.newKeySet<ServerSocket>()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val history = ArrayDeque<ByteArray>()
    private var stored = 0
    private var paired = false
    private var idleSince = SystemClock.elapsedRealtime()
    private var stream: Stream? = null

    private class Stream(val client: String, val socket: Socket) {
        val queue = ArrayBlockingQueue<ByteArray>(64)
    }

    fun start() {
        thread(name = "Emocio-Web") {
            try {
                val local = bind("127.0.0.1")
                // The AVD's NAT ingress is separate from Android loopback. Never bind Wi-Fi or wildcard.
                val nat = if (BuildConfig.PHONE_PILOT) null else try { bind(BuildConfig.AVD_ADDRESS) } catch (_: IOException) { null }
                if (stopped.get()) return@thread
                timer.scheduleWithFixedDelay(::expire, 1, 1, TimeUnit.SECONDS)
                changed(BrowserStatus.PAIR)
                if (nat != null) thread(name = "Emocio-AVD") { accept(nat, BuildConfig.AVD_HOST) }
                accept(local, "127.0.0.1")
            } catch (_: IOException) {
                finish(BrowserStatus.FAILED)
            } catch (_: RejectedExecutionException) {
                close()
            }
        }
    }

    private fun bind(host: String): ServerSocket {
        val server = ServerSocket()
        listeners.add(server)
        try {
            if (stopped.get()) throw IOException()
            server.reuseAddress = true
            server.bind(InetSocketAddress(host, TerminalHttp.PORT), 12)
            return server
        } catch (e: IOException) {
            listeners.remove(server)
            server.close()
            throw e
        }
    }

    private fun accept(server: ServerSocket, peer: String) {
        try {
            while (!stopped.get()) {
                val socket = server.accept()
                sockets.add(socket)
                if (stopped.get() || socket.inetAddress.hostAddress != peer) {
                    drop(socket)
                    continue
                }
                try {
                    workers.execute {
                        try {
                            socket.soTimeout = 5000
                            socket.tcpNoDelay = true
                            val input = socket.getInputStream().buffered()
                            val request = try { TerminalHttp.read(input) } catch (_: IOException) {
                                return@execute socket.reply(400)
                            }
                            handle(socket, input, request)
                        } catch (_: IOException) {
                            // Normal browser disconnect or timeout. No input/output is logged.
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        } finally {
                            drop(socket)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    drop(socket)
                }
            }
        } catch (_: IOException) {
            finish(BrowserStatus.FAILED)
        }
    }

    private fun drop(socket: Socket) {
        sockets.remove(socket)
        runCatching { socket.close() }
    }

    private fun Socket.reply(status: Int, bytes: ByteArray = byteArrayOf(), type: String = "text/plain") {
        val out = getOutputStream()
        out.write(TerminalHttp.headers(status, type, bytes.size))
        if (bytes.isNotEmpty()) out.write(bytes)
    }

    // One response avoids losing a required script when several simultaneous requests
    // race across the emulator's NAT. Only packaged code receives the response nonce.
    private fun serve(socket: Socket, path: String) {
        if (path != "/") return socket.reply(404)
        fun asset(name: String) = assets.open(name).bufferedReader().use { it.readText() }
        val nonce = Base64.getEncoder().encodeToString(ByteArray(18).also(SecureRandom()::nextBytes))
        val template = asset("browser/index.html")
        val page = buildString {
            append(template.substringBefore("<link rel=\"stylesheet\"")
                .replace("<html lang=\"en\">", "<html lang=\"en\" data-direct=\"true\">"))
            append("<style>").append(asset("term/xterm.css")).append('\n')
            append(asset("browser/style.css")).append("</style>\n</head>")
            append(template.substringAfter("</head>").substringBefore("</body>"))
            for (name in listOf("term/xterm.js", "term/addon-fit.js", "browser/client.js")) {
                append("<script nonce=\"$nonce\">").append(asset(name)).append("\n</script>\n")
            }
            append("</body></html>")
        }.toByteArray()
        val out = socket.getOutputStream()
        out.write(TerminalHttp.headers(200, "text/html; charset=utf-8", page.size, nonce = nonce))
        out.write(page)
        socket.shutdownOutput()
    }

    private fun handle(socket: Socket, input: InputStream, req: TerminalRequest) {
        if (req.method == "GET") return serve(socket, req.path)
        val id = req.headers["x-client-id"] ?: return socket.reply(403)
        if (!id.matches(Regex("[0-9a-fA-F-]{36}"))) return socket.reply(403)
        if (req.path == "/pair") {
            val (status, token) = synchronized(this) {
                pairing.pair(req.body.decodeToString()).also {
                    if (it.first == 200) {
                        paired = true
                        idleSince = SystemClock.elapsedRealtime()
                        remember("Web terminal ready\r\n".toByteArray())
                        changed(BrowserStatus.RECONNECT)
                    }
                }
            }
            try { socket.reply(status, token.toByteArray()) }
            finally { if (status == 410) finish(BrowserStatus.EXPIRED) }
            return
        }
        if (!pairing.authorized(req.headers["authorization"])) return socket.reply(401)
        if (req.path == "/stream") return stream(Stream(id, socket), input)
        if (req.path !in listOf("/stop", "/input", "/resize")) return socket.reply(404)
        val status = synchronized(this) {
            when {
                stopped.get() || stream?.client != id -> 409
                req.path == "/stop" -> 204
                req.body.isEmpty() -> 400
                req.path == "/input" -> send(1, req.body)
                else -> resize(req.body.decodeToString())
            }
        }
        try { socket.reply(status) }
        finally { if (status == 204 && req.path == "/stop") close() }
    }

    private fun send(kind: Int, bytes: ByteArray) =
        if (TerminalIO.fromWeb(this, kind, bytes)) 204 else 409

    private fun resize(text: String): Int {
        if (!Regex("[0-9]{1,4},[0-9]{1,4}").matches(text)) return 400
        val (cols, rows) = text.split(",").map(String::toInt)
        if (cols !in 1..1000 || rows !in 1..1000) return 400
        return send(2, ByteBuffer.allocate(4).putShort(cols.toShort()).putShort(rows.toShort()).array())
    }

    private fun stream(next: Stream, input: InputStream) {
        val replay = synchronized(this) {
            expire()
            if (stream != null || stopped.get()) null else {
                stream = next
                changed(BrowserStatus.CONNECTED)
                ByteBuffer.allocate(stored).apply { history.forEach { put(it) } }.array()
            }
        } ?: return next.socket.reply(409)
        try {
            next.socket.soTimeout = 0
            // A waiting fetch can be cancelled while the PTY is silent. Detect EOF without
            // injecting keepalive bytes into the terminal.
            val writer = Thread.currentThread()
            try {
                workers.execute {
                    try { input.read() } catch (_: IOException) { /* disconnected */ }
                    synchronized(this) {
                        if (stream === next) {
                            drop(next.socket)
                            writer.interrupt()
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                return next.socket.reply(503)
            }
            val out = next.socket.getOutputStream()
            out.write(TerminalHttp.headers(200, "application/octet-stream", null, replay.size))
            out.write(replay)
            while (!stopped.get()) out.write(next.queue.take())
        } finally {
            synchronized(this) {
                stream = null
                idleSince = SystemClock.elapsedRealtime()
                if (!stopped.get()) changed(BrowserStatus.RECONNECT)
            }
        }
    }

    private fun remember(bytes: ByteArray) {
        history.addLast(bytes)
        stored += bytes.size
        while (stored > 128 * 1024) stored -= history.removeFirst().size
    }

    @Synchronized override fun output(bytes: ByteArray) {
        if (!paired || stopped.get()) return
        remember(bytes)
        stream?.let { if (!it.queue.offer(bytes)) drop(it.socket) }
    }

    @Synchronized private fun expire() {
        if ((!paired && pairing.code == null) ||
            (stream == null && SystemClock.elapsedRealtime() - idleSince >= 120000)) {
            finish(BrowserStatus.EXPIRED)
        }
    }

    override fun close() = finish(BrowserStatus.OFF)

    // Never wait on a worker holding this endpoint's monitor from TerminalIO.disableWeb().
    private fun finish(status: BrowserStatus) {
        if (!stopped.compareAndSet(false, true)) return
        pairing.revoke()
        timer.shutdownNow()
        listeners.forEach { runCatching { it.close() } }
        sockets.forEach(::drop)
        workers.shutdownNow()
        ended(status)
    }
}
