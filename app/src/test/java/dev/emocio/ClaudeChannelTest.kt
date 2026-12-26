package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.ByteBuffer
import javax.crypto.KeyGenerator

class ClaudeChannelTest {
    private fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun frame(payload: ByteArray) = ByteBuffer.allocate(payload.size + 4)
        .putInt(payload.size).put(payload).array()
    private val dummy = "fixture-not-a-real-login".toByteArray()

    @Test fun shellAndStudioProfilesHaveIndependentChannelsAndRecords() {
        val profiles = LoginProfile.entries
        assertEquals(listOf(3, 4, 5), profiles.map { it.port })
        assertEquals(listOf('C', 'A', 'X'), profiles.map { it.hello })
        assertEquals("auth.sock", LoginProfile.SHELL.socket)
        assertEquals("claude", LoginProfile.SHELL.id)
        assertEquals(profiles.size, profiles.distinctBy { it.socket }.size)
        val k = key()
        for (owner in profiles) {
            val encrypted = ClaudeEnvelope.seal(k, dummy, owner)
            assertArrayEquals(dummy, ClaudeEnvelope.open(k, encrypted, owner))
            for (other in profiles - owner) {
                assertThrows(Exception::class.java) { ClaudeEnvelope.open(k, encrypted, other) }
            }
        }
    }

    @Test fun authenticatedEnvelopeIsRandomizedAndBoundToTheKey() {
        val k = key()
        val a = ClaudeEnvelope.seal(k, dummy)
        assertFalse(a.contentEquals(ClaudeEnvelope.seal(k, dummy)))
        assertFalse(a.decodeToString().contains(dummy.decodeToString()))
        assertArrayEquals(dummy, ClaudeEnvelope.open(k, a))
        assertThrows(Exception::class.java) { ClaudeEnvelope.open(key(), a) }
        a[a.lastIndex] = (a.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { ClaudeEnvelope.open(k, a) }
        assertThrows(Exception::class.java) { ClaudeEnvelope.open(k, ByteArray(28)) }
        assertThrows(Exception::class.java) { ClaudeEnvelope.seal(k, ByteArray(65537)) }
        assertTrue(ClaudeEnvelope.open(k, ClaudeEnvelope.seal(k, ByteArray(0))).isEmpty())
    }

    private fun exchange(initial: ByteArray?, input: ByteArray, persist: (ByteArray) -> Boolean): ByteArray {
        val output = ByteArrayOutputStream()
        ClaudeChannel.exchange(input.inputStream(), output, initial, persist = persist)
        return output.toByteArray()
    }
    @Test fun noOptInNeverAcceptsData() {
        assertArrayEquals(ByteArray(4) { -1 }, exchange(null, frame(dummy)) { error("Unexpected write") })
    }
    @Test fun saveRotateLogoutAndAck() {
        val saved = mutableListOf<ByteArray>()
        val received = exchange(dummy.clone(), frame(dummy) + frame(ByteArray(0))) {
            saved.add(it.clone())
            true
        }
        assertArrayEquals(frame(dummy) + byteArrayOf(1, 1), received)
        assertArrayEquals(dummy, saved.first())
        assertTrue(saved.last().isEmpty())
    }
    @Test fun onlyAFinalCheckpointCanReleaseAnActiveLogin() {
        var complete = false
        fun run(packet: ByteArray): ByteArray {
            val result = ByteArrayOutputStream()
            ClaudeChannel.exchange(packet.inputStream(), result, ByteArray(0), {complete=true; true}) { true }
            return result.toByteArray()
        }
        run(frame(dummy))
        assertFalse(complete)
        assertArrayEquals(ByteArray(4) + byteArrayOf(1), run(ByteBuffer.allocate(4).putInt(-2).array()))
        assertTrue(complete)
    }

    @Test fun truncatedOrOversizedFramesCannotChangeTheVault() {
        for (packet in listOf(frame(dummy).dropLast(1).toByteArray(), frame(ByteArray(65537)), ByteArray(4) { -1 })) {
            var changed = false
            assertThrows(IOException::class.java) { exchange(ByteArray(0), packet) { changed = true; true } }
            assertFalse(changed)
        }
        assertArrayEquals(ByteArray(5), exchange(ByteArray(0),frame(dummy)) { false })
    }
}
