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
        val length = input.readInt()
        if (length !in 1..LIMIT) throw IOException("Invalid PTY size")
        return ByteArray(length).also { input.readFully(it) }
    }
}

/** Transient scrollback. Only the terminal activity and this session can access the stream. */
internal object TerminalIO {
    private const val CAPACITY = 256 * 1024
    private var active: TerminalConnection? = null
    private var listener: ((ByteArray) -> Unit)? = null
    private val history = ArrayDeque<ByteArray>()
    private var size = 0

    fun bind(connection: TerminalConnection?) {
        active = connection
        listener = null
        history.clear()
        size = 0
    }

    fun receive(connection: TerminalConnection, bytes: ByteArray) {
        if (connection !== active) return
        history.addLast(bytes)
        size += bytes.size
        while (size > CAPACITY) size -= history.removeFirst().size
        listener?.invoke(bytes)
    }

    fun attach(callback: (ByteArray) -> Unit) {
        listener = callback
        if (size == 0) return
        val buffer = ByteBuffer.allocate(size)
        history.forEach { buffer.put(it) }
        callback(buffer.array())
    }

    fun detach(callback: (ByteArray) -> Unit) {
        if (listener == callback) listener = null
    }

    fun write(data: ByteArray) {
        if (data.isEmpty()) return
        active?.send(1, data)
    }

    fun resize(cols: Int, rows: Int) {
        if (cols !in 1..1000 || rows !in 1..1000) return
        active?.send(2, ByteBuffer.allocate(4).putShort(cols.toShort()).putShort(rows.toShort()).array())
    }
}

/** Binary frames travel over a private Unix socket, never the boot/control line or Logcat. */
internal class TerminalConnection(private val path: File, private val disconnected: () -> Unit) : Closeable {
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
                            while (!closed.get()) out.write(outgoing.take())
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        } catch (_: IOException) {
                            if (!closed.get()) disconnected()
                        }
                    }
                    val input = DataInputStream(endpoint.inputStream.buffered())
                    while (!closed.get()) {
                        val bytes = TerminalFrame.read(input)
                        pending.acquire()
                        main.post {
                            try {
                                TerminalIO.receive(this, bytes)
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

    fun send(kind: Int, bytes: ByteArray) {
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
        outgoing.clear()
    }
}
