package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException

class WebTerminalTest {
    @Test fun clientCanSendOnlyBoundedKeystrokesAndValidWindowSizes() {
        fun read(frame: ByteArray) = TerminalFrame.readClient(DataInputStream(frame.inputStream()))
        val keys = ByteArray(16384) { it.toByte() }
        assertArrayEquals(keys, read(TerminalFrame.encode(1, keys)).second)
        val size = byteArrayOf(0, 80, 0, 24)
        assertEquals(2, read(TerminalFrame.encode(2, size)).first)
        for (bad in listOf(
            byteArrayOf(1, 0, 0, 0, 0), byteArrayOf(1, 0, 0, 64, 1),
            byteArrayOf(1, 0, 0, 0, 1), TerminalFrame.encode(3, size),
            TerminalFrame.encode(2, size.copyOf(3)), TerminalFrame.encode(2, ByteArray(4)),
            TerminalFrame.encode(2, byteArrayOf(0, 24, 4, 0))
        )) assertThrows(IOException::class.java) { read(bad) }
    }

    @Test fun privateOutputNeverTravelsToBrowserOrReplays() {
        val sink = TerminalSink { _, _ -> }
        val shown = mutableListOf<String>()
        val web = object : WebEndpoint {
            override fun output(bytes: ByteArray) = fail()
            override fun close() {}
        }
        try {
            TerminalIO.bind(sink)
            TerminalIO.attach({ fail() }, { shown.add(it.decodeToString()) })
            val (kind, data) = TerminalFrame.guest(DataInputStream(
                TerminalFrame.encode(4, "example".toByteArray()).inputStream()))
            TerminalIO.receive(sink, data, kind)
            assertTrue(TerminalIO.enableWeb(web))
            TerminalIO.receive(sink, data, kind)
            TerminalIO.attach({ fail() }, { fail() })
            assertEquals(listOf("example"), shown)
        } finally {
            TerminalIO.bind(null)
        }
    }

    @Test fun sharingIsExclusiveLiveOnlyAndScopedToOneBinding() {
        val sent = mutableListOf<Int>()
        val pty = TerminalSink { kind, _ -> sent.add(kind) }
        val seen = mutableListOf<String>()
        val web = object : WebEndpoint {
            var closed = false
            override fun output(bytes: ByteArray) { seen.add(bytes.decodeToString()) }
            override fun close() { closed = true }
        }
        val keys = "key".toByteArray()
        try {
            assertFalse(TerminalIO.enableWeb(web))
            TerminalIO.bind(pty)
            TerminalIO.receive(pty, "private".toByteArray())
            TerminalIO.write(keys)
            assertTrue(TerminalIO.enableWeb(web))
            assertFalse(TerminalIO.enableWeb(web))
            TerminalIO.write(keys)
            TerminalIO.resize(80, 24)
            TerminalIO.receive(pty, "live".toByteArray())
            assertEquals(listOf("live"), seen)
            assertTrue(TerminalIO.fromWeb(web, 2, byteArrayOf(0, 80, 0, 24)))
            assertEquals(listOf(1, 2), sent)
            TerminalIO.bind(pty)
            assertTrue(web.closed)
            assertFalse(TerminalIO.fromWeb(web, 1, keys))
            TerminalIO.receive(pty, keys)
            assertEquals(listOf("live"), seen)
            TerminalIO.write(keys)
            assertEquals(listOf(1, 2, 1), sent)
        } finally {
            TerminalIO.bind(null)
        }
    }
}
