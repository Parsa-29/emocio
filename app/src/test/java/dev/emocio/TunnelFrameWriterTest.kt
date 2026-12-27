package dev.emocio

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TunnelFrameWriterTest {
    @Test fun headerAndPayloadShareOneWriteWithNoStaleBytes() {
        val sink = object : ByteArrayOutputStream() {
            var calls = 0
            override fun write(b: Int) { calls++; super.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) { calls++; super.write(b, off, len) }
        }
        val frames = TunnelFrameWriter(sink)
        val expected = ByteArrayOutputStream()
        val reference = DataOutputStream(expected)
        val data = ByteArray(16384) { it.toByte() }
        for ((kind, n) in listOf(2 to 0, 3 to data.size, 3 to 7, 4 to 0)) {
            frames.write(kind, 0x7F00FF02, data.takeIf { n > 0 }, n)
            reference.writeByte(kind)
            reference.writeInt(0x7F00FF02)
            reference.writeShort(n)
            reference.write(data, 0, n)
        }
        assertArrayEquals(expected.toByteArray(), sink.toByteArray())
        assertEquals(4, sink.calls)
    }
}
