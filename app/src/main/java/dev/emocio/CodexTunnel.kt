package dev.emocio

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.Closeable
import java.io.DataInputStream
import java.io.OutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The only local endpoint is QEMU's socket inside this app's private session directory. */
internal class CodexTunnel(private val socket: File, private val terminal: Boolean = false) : Closeable {
    // See lab/linux/tunnel.py. Big endian kind (1), stream ID (4), payload length (2).
    private companion object {
        const val OPEN = 1
        const val READY = 2
        const val DATA = 3
        const val CLOSE = 4
        const val LIMIT = TunnelFrameWriter.MAX_PAYLOAD
        const val MAX_STREAMS = 8
    }

    private val started = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val transport = Executors.newSingleThreadExecutor()
    private val workers = ThreadPoolExecutor(
        0, 2 * MAX_STREAMS, 30, TimeUnit.SECONDS, SynchronousQueue()
    )
    private val streams = ConcurrentHashMap<Int, Stream>()
    @Volatile private var local: LocalSocket? = null
    private lateinit var output: TunnelFrameWriter

    fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        try {
            transport.execute {
                try {
                    connect()
                } catch (_: IOException) {
                    // Closing a session also interrupts reads. Never emit tunnel data to Logcat.
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    close()
                }
            }
        } catch (_: RejectedExecutionException) {
            close()
        }
    }

    private fun connect() {
        val address = LocalSocketAddress(socket.path, LocalSocketAddress.Namespace.FILESYSTEM)
        repeat(600) {
            if (closed.get()) return
            val endpoint = LocalSocket()
            local = endpoint
            if (closed.get()) {
                endpoint.close()
                return
            }
            try {
                endpoint.connect(address)
            } catch (_: IOException) {
                endpoint.close()
                Thread.sleep(100)
                return@repeat
            }
            output = TunnelFrameWriter(endpoint.outputStream)
            receive(DataInputStream(endpoint.inputStream.buffered()))
            return
        }
    }

    private fun receive(input: DataInputStream) {
        while (!closed.get()) {
            val kind = input.readUnsignedByte()
            val id = input.readInt()
            val length = input.readUnsignedShort()
            if (id <= 0 || length > LIMIT) return
            when (kind) {
                OPEN -> {
                    if (length !in 1..64 || streams.containsKey(id)) return
                    val request = ByteArray(length).also { input.readFully(it) }
                    val host = DestinationPolicy.host(request.toString(Charsets.US_ASCII), terminal)
                    if (host == null || streams.size >= MAX_STREAMS) {
                        send(CLOSE, id)
                    } else {
                        val stream = Stream(id)
                        streams[id] = stream
                        stream.execute { stream.connect(host) }
                    }
                }
                DATA -> {
                    if (length == 0) return
                    val data = ByteArray(length).also { input.readFully(it) }
                    streams[id]?.enqueue(data)
                }
                CLOSE -> {
                    if (length != 0) return
                    streams[id]?.finish(notify = false)
                }
                else -> return
            }
        }
    }

    // Serialize complete frames only. Never hold this lock while resolving or dialing.
    private val writer = Any()
    private fun send(kind: Int, id: Int, bytes: ByteArray? = null, length: Int = 0) {
        synchronized(writer) {
            if (closed.get()) return
            try {
                output.write(kind, id, bytes, length)
            } catch (_: IOException) {
                close()
            }
        }
    }

    private inner class Stream(private val id: Int) {
        private val remote = Socket(Proxy.NO_PROXY)
        private val queue = ArrayBlockingQueue<ByteArray>(16)
        private val ended = AtomicBoolean()

        fun execute(task: () -> Unit) {
            try {
                workers.execute {
                    try {
                        if (!ended.get()) task()
                    } catch (_: IOException) {
                        // A failed dial or remote disconnect ends only this stream.
                    } catch (_: SecurityException) {
                        // A denied Android network request is also a failed dial.
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    } finally {
                        finish()
                    }
                }
            } catch (_: RejectedExecutionException) {
                finish()
            }
        }

        fun connect(host: String) {
            // Resolve once on Android and connect by the checked address. TLS stays in Codex.
            val ip = InetAddress.getAllByName(host).firstOrNull(DestinationPolicy::isPublic)
                ?: return
            if (ended.get()) return
            remote.connect(InetSocketAddress(ip, 443), 10_000)
            remote.soTimeout = 180_000
            remote.tcpNoDelay = true
            val source = remote.getInputStream()
            val sink = remote.getOutputStream()
            execute {
                while (!ended.get()) {
                    val bytes = queue.take()
                    if (bytes.isEmpty()) break
                    sink.write(bytes)
                }
            }
            if (ended.get()) return
            send(READY, id)
            val buffer = ByteArray(LIMIT)
            while (!ended.get()) {
                val n = source.read(buffer)
                if (n < 0) return
                if (n > 0) send(DATA, id, buffer, n)
            }
        }

        fun enqueue(bytes: ByteArray) {
            if (!queue.offer(bytes)) finish()
        }

        fun finish(notify: Boolean = true) {
            if (!ended.compareAndSet(false, true)) return
            streams.remove(id, this)
            queue.clear()
            queue.offer(ByteArray(0))
            runCatching { remote.close() }
            if (notify) send(CLOSE, id)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        local?.let {
            runCatching { it.shutdownInput() }
            runCatching { it.shutdownOutput() }
            runCatching { it.close() }
        }
        transport.shutdownNow()
        workers.shutdownNow()
        streams.values.forEach { it.finish(notify = false) }
    }
}

/** One socket write per complete virtio frame. Call only while holding the tunnel writer lock. */
internal class TunnelFrameWriter(private val output: OutputStream) {
    companion object {
        const val MAX_PAYLOAD = 16384
        private const val HEADER = 7
    }

    private val frame = ByteBuffer.allocate(HEADER + MAX_PAYLOAD)

    fun write(kind: Int, id: Int, bytes: ByteArray?, length: Int) {
        require(length in 0..MAX_PAYLOAD && length <= (bytes?.size ?: 0))
        frame.clear()
        frame.put(kind.toByte()).putInt(id).putShort(length.toShort())
        if (length > 0) frame.put(requireNotNull(bytes), 0, length)
        output.write(frame.array(), frame.arrayOffset(), frame.position())
    }
}
