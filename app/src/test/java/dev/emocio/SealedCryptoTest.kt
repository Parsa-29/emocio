package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.AEADBadTagException

class SealedCryptoTest {
    private val id = "AQEBAQEBAQEBAQEBAQEBAQ"
    private fun keys(challenge: Byte = 4) =
        SealedCrypto(id, ByteArray(32) { 2 }, ByteArray(16) { 3 }, ByteArray(32) { challenge })

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun webCryptoVectorsForBothDirectionsAndSuccessiveCounters() {
        val keys = keys()
        val proof = hex("000000000000000000000000f33bf6763c31c4e16d172d8753ebeb7625")
        val input = hex("000000000000000000000001d4216f8a9a215fb64fc72813e88afcc2bd21f115")
        val ready = hex("0000000000000000000000005c170ca457b3e96e3bb7ed8b127bdee945")
        val output = hex("00000000000000000000000174bb557464be8ebeb5be71ab5e68d498007846d4")
        assertArrayEquals(byteArrayOf(0), keys.input.open(proof))
        assertArrayEquals(byteArrayOf(1, 65, 66, 67), keys.input.open(input))
        assertArrayEquals(ready, keys.output.seal(0))
        assertArrayEquals(output, keys.output.seal(3, "ABC".toByteArray()))
    }

    @Test fun packetsMustMatchAttachmentDirectionAndCounter() {
        val sender = keys()
        val proof = sender.input.seal(0)
        val input = sender.input.seal(1, byteArrayOf(42))
        assertThrows(AEADBadTagException::class.java) { keys(5).input.open(proof) }
        assertThrows(AEADBadTagException::class.java) { keys().output.open(proof) }
        assertThrows(IllegalArgumentException::class.java) { keys().input.open(input) }
        val receiver = keys()
        assertArrayEquals(byteArrayOf(0), receiver.input.open(proof))
        val duplicate = keys()
        duplicate.input.open(proof)
        assertThrows(IllegalArgumentException::class.java) { duplicate.input.open(proof) }
        input[input.lastIndex]++
        assertThrows(AEADBadTagException::class.java) { receiver.input.open(input) }
    }

    @Test fun requiresCanonicalBase64UrlAndExactLengths() {
        assertTrue(SealedCrypto.canonical(id, 16))
        assertFalse(SealedCrypto.canonical(id.dropLast(1) + "R", 16))
        assertFalse(SealedCrypto.canonical(id + "==", 16))
        assertFalse(SealedCrypto.canonical(Base64.getEncoder().encodeToString(ByteArray(32) { -1 }), 32))
        assertFalse(SealedCrypto.canonical(id, 32))
        assertFalse(SealedCrypto.canonical("!", 16))
    }

    @Test fun boundedPacketSizes() {
        val bytes = ByteArray(TerminalFrame.LIMIT) { it.toByte() }
        val packet = keys().output.seal(3, bytes)
        assertEquals(TerminalFrame.LIMIT + 29, packet.size)
        assertArrayEquals(byteArrayOf(3) + bytes, keys().output.open(packet))
        assertThrows(IllegalArgumentException::class.java) { keys().output.seal(3, bytes + 0) }
        assertThrows(IllegalArgumentException::class.java) { keys().input.open(ByteArray(28)) }
    }
}
