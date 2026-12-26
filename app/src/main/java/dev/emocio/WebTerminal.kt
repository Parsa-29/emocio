package dev.emocio

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** One opt-in, same-UID connection to the current terminal. No network listener. */
internal class WebTerminal(private val path: File) : WebEndpoint {
    private companion object {
        // Serialize bind/unlink on rapid toggles. Only the latest pending enable can be live.
        val listener = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy())
    }

    private val stopped = AtomicBoolean()
    private val client = AtomicReference<Client?>()
    @Volatile private var bound: LocalSocket? = null

    fun start(failed: () -> Unit) = listener.execute {
        if (stopped.get()) return@execute
        try {
            Files.deleteIfExists(path.toPath())
            LocalSocket().use { socket ->
                socket.bind(LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM))
                // This constructor calls listen and borrows the bound descriptor.
                val server = LocalServerSocket(socket.fileDescriptor)
                try {
                    bound = socket
                    while (!stopped.get()) {
                        val peer = server.accept()
                        val next = Client(peer)
                        val uid = runCatching { peer.peerCredentials.uid }.getOrNull()
                        if (uid != Process.myUid() || !client.compareAndSet(null, next)) {
                            peer.close()
                        } else if (stopped.get()) {
                            next.close()
                        } else {
                            next.start()
                        }
                    }
                } finally {
                    server.close()
                }
            }
        } catch (_: IOException) {
            // Expected when Stop interrupts accept.
        } finally {
            bound = null
            runCatching { Files.deleteIfExists(path.toPath()) }
            if (!stopped.get()) {
                close()
                failed()
            }
        }
    }

    override fun output(bytes: ByteArray) {
        client.get()?.let { if (!it.queue.offer(bytes)) it.close() }
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        client.get()?.close()
        // Wake blocking accept. The listener thread owns close and unlink.
        runCatching { bound?.shutdownInput() }
    }

    private inner class Client(val socket: LocalSocket) {
        val queue = ArrayBlockingQueue<ByteArray>(64)
        private val writer = thread(start = false, name = "WebTerminal-output") {
            try {
                val output = socket.outputStream
                output.write(TerminalFrame.encode(3, "Web terminal ready\r\n".toByteArray()))
                while (client.get() === this) output.write(TerminalFrame.encode(3, queue.take()))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: IOException) {
                // A disconnect must not stop the guest.
            } finally {
                close()
            }
        }

        fun start() {
            writer.start()
            thread(name = "WebTerminal-input") {
                try {
                    val input = DataInputStream(socket.inputStream.buffered())
                    while (client.get() === this) {
                        val (kind, data) = TerminalFrame.readClient(input)
                        if (client.get() !== this || !TerminalIO.fromWeb(this@WebTerminal, kind, data)) break
                    }
                } catch (_: IOException) {
                    // EOF or invalid framing closes just this client.
                } finally {
                    close()
                }
            }
        }

        fun close() {
            if (!client.compareAndSet(this, null)) return
            writer.interrupt()
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            runCatching { socket.close() }
        }
    }
}
