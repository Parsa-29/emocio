package dev.emocio

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.Looper
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

internal object TerminalFrame {
    const val LIMIT = 16384

    fun encode(kind: Int, bytes: ByteArray): ByteArray {
        require(bytes.size in 1..LIMIT)
        return ByteBuffer.allocate(5 + bytes.size).put(kind.toByte()).putInt(bytes.size).put(bytes).array()
    }

    fun read(input: DataInputStream): ByteArray {
        if (input.readUnsignedByte() != 3) throw IOException("Invalid PTY frame")
        return payload(input)
    }

    fun guest(input: DataInputStream): Pair<Int, ByteArray> {
        val kind = input.readUnsignedByte()
        if (kind !in 3..4 && kind !in 8..10) throw IOException("Invalid guest frame")
        return kind to payload(input)
    }

    fun readClient(input: DataInputStream, kind: Int = input.readUnsignedByte()): Pair<Int, ByteArray> {
        if (kind !in 1..2) throw IOException("Invalid client frame")
        val data = payload(input)
        if (kind == 2) {
            val size = ByteBuffer.wrap(data)
            if (data.size != 4 || size.short.toInt() !in 1..1000 || size.short.toInt() !in 1..1000)
                throw IOException("Invalid terminal dimensions")
        }
        return kind to data
    }

    private fun payload(input: DataInputStream): ByteArray {
        val length = input.readInt()
        if (length !in 1..LIMIT) throw IOException("Invalid PTY size")
        return ByteArray(length).also { input.readFully(it) }
    }
}

internal fun interface TerminalSink {
    fun send(kind: Int, bytes: ByteArray)
}

internal interface WebEndpoint : Closeable {
    fun output(bytes: ByteArray)
    fun workspaceReply(bytes: ByteArray) {}
}

/** Scrollback stays on the main thread. Synchronize the web reader with writer changes. */
internal object TerminalIO {
    private const val CAPACITY = 256 * 1024
    @Volatile var workspace = false
        private set
    private var web: WebEndpoint? = null
    private var active: TerminalSink? = null
    private var listener: ((ByteArray) -> Unit)? = null
    private var privateListener: ((ByteArray) -> Unit)? = null
    private val history = ArrayDeque<ByteArray>()
    private var size = 0

    private var variableResult: ((Boolean) -> Unit)? = null

    @Synchronized fun variables(bytes: ByteArray, callback: (Boolean) -> Unit): Boolean {
        val sink = active ?: return false
        if (!workspace || web != null || variableResult != null || bytes.size !in 2..8192) return false
        variableResult = callback
        sink.send(9, bytes)
        return true
    }

    @Synchronized fun enableWeb(endpoint: WebEndpoint): Boolean {
        if (active == null || web != null || variableResult != null) return false
        web = endpoint
        return true
    }

    @Synchronized fun disableWeb() {
        val previous = web
        web = null
        previous?.close()
    }

    @Synchronized fun fromWeb(endpoint: WebEndpoint, kind: Int, bytes: ByteArray): Boolean {
        // Input, resize, reviewed file transfer and workspace requests only.
        // In particular, kind 9 is reserved for local project secrets.
        if (endpoint !== web || (kind !in 1..2 && kind != 6 && kind != 8)) return false
        active?.send(kind, bytes)
        return true
    }

    @Synchronized fun bind(connection: TerminalSink?) {
        disableWeb()
        active = connection
        workspace = false
        variableResult?.invoke(false)
        variableResult = null
        listener = null
        privateListener = null
        history.clear()
        size = 0
    }

    fun receive(connection: TerminalSink, bytes: ByteArray, kind: Int = 3) {
        if (kind != 3) {
            try {
                if (kind == 8 && connection === active) web?.workspaceReply(bytes)
                if (kind == 9 && connection === active) {
                    val callback = variableResult
                    variableResult = null
                    callback?.invoke(bytes.contentEquals(byteArrayOf(1)))
                }
                if (kind == 10 && connection === active && bytes.contentEquals(byteArrayOf(1))) workspace = true
                if (kind == 4 && connection === active && web == null) privateListener?.invoke(bytes)
            } finally {
                bytes.fill(0)
            }
            return
        }
        if (connection !== active) return
        web?.output(bytes)
        history.addLast(bytes)
        size += bytes.size
        while (size > CAPACITY) size -= history.removeFirst().size
        listener?.invoke(bytes)
    }

    fun attach(callback: (ByteArray) -> Unit, privateOutput: ((ByteArray) -> Unit)? = null) {
        listener = callback
        privateListener = privateOutput
        if (size == 0) return
        val buffer = ByteBuffer.allocate(size)
        history.forEach { buffer.put(it) }
        callback(buffer.array())
    }

    fun detach(callback: (ByteArray) -> Unit) {
        if (listener == callback) {
            listener = null
            privateListener = null
        }
    }

    fun write(data: ByteArray) {
        if (web != null || data.isEmpty()) return
        active?.send(1, data)
    }

    fun resize(cols: Int, rows: Int) {
        if (web != null || cols !in 1..1000 || rows !in 1..1000) return
        active?.send(2, ByteBuffer.allocate(4).putShort(cols.toShort()).putShort(rows.toShort()).array())
    }
}

/** Binary frames travel over a private Unix socket, never the boot/control line or Logcat. */
internal class TerminalConnection(private val path: File, private val disconnected: () -> Unit) : Closeable, TerminalSink {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val closed = AtomicBoolean()
    private val outgoing = ArrayBlockingQueue<ByteArray>(64)
    private val pending = Semaphore(16)
    @Volatile private var socket: LocalSocket? = null

    fun start() {
        pool.execute {
            try {
                val address = LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM)
                repeat(600) {
                    if (closed.get()) return@execute
                    val endpoint = LocalSocket()
                    socket = endpoint
                    if (closed.get()) {
                        endpoint.close()
                        return@execute
                    }
                    try {
                        endpoint.connect(address)
                    } catch (_: IOException) {
                        endpoint.close()
                        Thread.sleep(100)
                        return@repeat
                    }
                    pool.execute {
                        try {
                            val out = endpoint.outputStream
                            while (!closed.get()) {
                                val frame = outgoing.take()
                                try { out.write(frame) } finally { frame.fill(0) }
                            }
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        } catch (_: IOException) {
                            if (!closed.get()) disconnected()
                        }
                    }
                    val input = DataInputStream(endpoint.inputStream.buffered())
                    while (!closed.get()) {
                        val (kind, bytes) = TerminalFrame.guest(input)
                        pending.acquire()
                        main.post {
                            try {
                                TerminalIO.receive(this, bytes, kind)
                            } finally {
                                pending.release()
                            }
                        }
                    }
                    return@execute
                }
            } catch (_: IOException) {
                // Normal when the VM exits.
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                // Concurrent shutdown.
            } finally {
                if (!closed.get()) disconnected()
            }
        }
    }

    override fun send(kind: Int, bytes: ByteArray) {
        if (closed.get()) return
        val count = (bytes.size + TerminalFrame.LIMIT - 1) / TerminalFrame.LIMIT
        // A dropped character can change a command. Never enqueue a partial paste.
        if (count > outgoing.remainingCapacity()) {
            disconnected()
            return
        }
        for (offset in bytes.indices step TerminalFrame.LIMIT) {
            outgoing.add(TerminalFrame.encode(kind,
                bytes.copyOfRange(offset, minOf(bytes.size, offset + TerminalFrame.LIMIT))))
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        pool.shutdownNow()
        socket?.let {
            runCatching { it.shutdownInput() }
            runCatching { it.shutdownOutput() }
            runCatching { it.close() }
        }
        while (true) (outgoing.poll() ?: break).fill(0)
    }
}
