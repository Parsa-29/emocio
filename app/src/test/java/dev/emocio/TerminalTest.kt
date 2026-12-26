package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import java.io.*

class TerminalTest {
    @Test fun isolatedHostsAndBoot() {
        assertNull(DestinationPolicy.host("dl-cdn.alpinelinux.org:443"))
        assertNull(DestinationPolicy.host("api.openai.com:443", true))
        for (host in listOf("dl-cdn.alpinelinux.org", "downloads.claude.ai", "api.anthropic.com")) {
            assertEquals(host, DestinationPolicy.host("$host:443", true))
            assertNull(DestinationPolicy.host("$host.evil:443", true))
            assertNull(DestinationPolicy.host("$host:80", true))
        }
        val events = GuestEvents(true)
        assertNull(events.accept("AC LINUX aarch64 6.12.123-0-virt"))
        assertEquals(LocalPhase.READY, events.accept("AC READY"))
        assertThrows(IllegalStateException::class.java) { GuestEvents().accept("AC READY") }
    }

    @Test fun protocolPreservesBytesAndRejectsUnboundedFrames() {
        val data = byteArrayOf(0, 27, -1, 13, 10)
        val packet = TerminalFrame.encode(3, data)
        assertArrayEquals(byteArrayOf(3, 0, 0, 0, 5) + data, packet)
        fun read(frame: ByteArray) = TerminalFrame.read(DataInputStream(frame.inputStream()))
        assertArrayEquals(data, read(packet))
        assertThrows(IOException::class.java) { read(byteArrayOf(3, 127, -1, -1, -1)) }
        assertThrows(IOException::class.java) { read(TerminalFrame.encode(1, data)) }
        assertThrows(IOException::class.java) { read(packet.copyOf(7)) }
    }

    @Test fun bootDoesNotResetUserPackages() {
        val folder = java.nio.file.Files.createTempDirectory("terminal").toFile()
        try {
            val files = RuntimeFiles(folder) { Long.MAX_VALUE }
            val names = listOf("Image", "initrd", "linux.ext4", "terminal.ext4")
            val manifest = names.joinToString("\n") { "$it 1 2d711642b726b04401627ca9fbac32f5c8530fb1903cc4db02258717921a4881" }
            val zipped = ByteArrayOutputStream()
            java.util.zip.GZIPOutputStream(zipped).use { it.write(120) }
            fun install() = files.install(manifest, { zipped.toByteArray().inputStream() }) {}
            install()
            val disk = folder.resolve("terminal.ext4")
            disk.writeText("y")
            install()
            assertEquals("y", disk.readText())
            assertFalse(folder.resolve("workspace.ext4").exists())
            disk.writeText("truncated")
            assertThrows(IOException::class.java) { install() }
        } finally {
            folder.deleteRecursively()
        }
    }
}
