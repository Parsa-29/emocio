package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class DirectTerminalAndroidTest {
    private val id = UUID.randomUUID().toString()
    private var token = ""

    private fun request(path: String, body: String = "", client: String = id): Socket {
        val method = if (path == "/" || path == "/client.js") "GET" else "POST"
        val s = Socket("127.0.0.1", 18787)
        s.soTimeout = 3000
        val lines = listOf("$method $path HTTP/1.1", "Host: 127.0.0.1:18787",
            "Origin: http://127.0.0.1:18787", "Content-Length: ${body.length}",
            "X-Client-Id: $client", "Authorization: Bearer $token", "", body)
        s.getOutputStream().write(lines.joinToString("\r\n").toByteArray())
        return s
    }

    private fun reply(path: String, status: Int, body: String = "", client: String = id): String =
        request(path, body, client).use {
            val text = it.getInputStream().bufferedReader().readText()
            assertEquals(status.toString(), text.substringBefore("\r").split(" ")[1])
            text.substringAfter("\r\n\r\n")
        }

    @Test fun directBrowserUsesTheAppPtyWithoutAdbAndRevokesAccess() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val queue = ArrayBlockingQueue<ByteArray>(4)
        val pty = TerminalSink { _, data -> queue.offer(data) }
        val ready = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val server = DirectTerminal(inst.targetContext.assets, {ready.countDown()}, {closed.countDown()})
        try {
            inst.runOnMainSync {
                TerminalIO.bind(pty)
                TerminalIO.receive(pty, "hidden".toByteArray())
                check(TerminalIO.enableWeb(server))
                server.start()
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            val page = reply("/", 200)
            assertTrue(page.contains("data-direct=\"true\""))
            assertFalse(page.contains("script defer src="))
            assertTrue(page.contains("<script nonce="))
            reply("/client.js", 404)
            reply("/stream", 401)
            reply("/pair", 403, "bad")
            val pin = requireNotNull(server.code)
            token = reply("/pair", 200, pin)
            reply("/pair", 409, pin)
            reply("/input", 409, "bad")
            request("/stream").use { stream ->
                val reader = stream.getInputStream().bufferedReader()
                assertTrue(reader.readLine().startsWith("HTTP/1.1 200"))
                while (!reader.readLine().isNullOrEmpty()) { /* consume headers */ }
                assertEquals("Web terminal ready", reader.readLine())
                reply("/stream", 409, client = UUID.randomUUID().toString())
                reply("/input", 409, "no", UUID.randomUUID().toString())
                reply("/resize", 400, "1,0")
                reply("/resize", 204, "80,24")
                assertArrayEquals(byteArrayOf(0,80,0,24), queue.poll())
                reply("/input", 204, "tty")
                assertEquals("tty", queue.poll()?.decodeToString())
                inst.runOnMainSync { TerminalIO.receive(pty, "live\n".toByteArray()) }
                assertEquals("live", reader.readLine())
                reply("/stop", 204)
                assertTrue(closed.await(3, TimeUnit.SECONDS))
                assertNull(reader.readLine())
            }
        } finally {
            inst.runOnMainSync { TerminalIO.bind(null) }
        }
    }
}
