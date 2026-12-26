package dev.emocio

import android.net.LocalSocket
import android.net.LocalSocketAddress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class WebTerminalAndroidTest {
    @Test fun privateSocketAllowsOneWriterAndClosesOnUnbind() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val path = inst.targetContext.filesDir.resolve("web-test.sock")
        val address = LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM)
        val received = LinkedBlockingQueue<ByteArray>()
        val pty = TerminalSink { _, bytes -> received.offer(bytes) }
        val web = WebTerminal(path)
        fun connect(): LocalSocket {
            repeat(100) {
                val client = LocalSocket()
                try {
                    client.connect(address)
                    client.soTimeout = 3000
                    return client
                } catch (_: IOException) {
                    client.close()
                    Thread.sleep(25)
                }
            }
            error("Web terminal did not bind")
        }
        try {
            inst.runOnMainSync {
                TerminalIO.bind(pty)
                TerminalIO.receive(pty, "private".toByteArray())
                check(TerminalIO.enableWeb(web))
                web.start {}
            }
            connect().use { first ->
                val input = DataInputStream(first.inputStream)
                assertEquals("Web terminal ready\r\n", TerminalFrame.read(input).decodeToString())
                connect().use { assertEquals(-1, it.inputStream.read()) }
                val bytes = byteArrayOf(0, 27, 13, -1)
                first.outputStream.write(TerminalFrame.encode(1, bytes))
                assertArrayEquals(bytes, received.poll(3, TimeUnit.SECONDS))
                inst.runOnMainSync { TerminalIO.receive(pty, bytes) }
                assertArrayEquals(bytes, TerminalFrame.read(input))
                first.outputStream.write(TerminalFrame.encode(3, bytes))
                assertEquals(-1, input.read())
            }
            connect().use { second ->
                val input = DataInputStream(second.inputStream)
                assertEquals("Web terminal ready\r\n", TerminalFrame.read(input).decodeToString())
                inst.runOnMainSync { TerminalIO.bind(null) }
                assertEquals(-1, input.read())
            }
            for (i in 1..100) {
                if (!path.exists()) break
                Thread.sleep(25)
            }
            assertFalse(path.exists())
        } finally {
            inst.runOnMainSync { TerminalIO.bind(null) }
        }
    }
}
