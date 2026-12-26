package dev.emocio

import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Fresh keys for each browser attachment. One producer and one consumer, each in strict order. */
internal class SealedCrypto(id: String, key: ByteArray, client: ByteArray, challenge: ByteArray) {
    companion object {
        const val OVERHEAD = 12 + 1 + 16 // IV, kind and GCM tag.

        fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        fun canonical(value: String, size: Int): Boolean {
            if (value.length != (size * 8 + 5) / 6) return false
            return try {
                val bytes = Base64.getUrlDecoder().decode(value)
                bytes.size == size && encode(bytes) == value
            } catch (_: IllegalArgumentException) {
                false
            }
        }
    }

    val input: Direction
    val output: Direction

    init {
        require(canonical(id, 16) && key.size == 32 && client.size == 16 && challenge.size == 32)
        // RFC 5869 extract and expand. Each 256-bit traffic key needs exactly one SHA-256 block.
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(client + challenge, "HmacSHA256"))
        val prk = mac.doFinal(key)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        prk.fill(0)
        fun derive(name: String): Direction {
            val info = "Emocio/v1/$id/$name".toByteArray()
            val bytes = mac.doFinal(info + 1)
            return Direction(SecretKeySpec(bytes, "AES"), info).also { bytes.fill(0) }
        }
        input = derive("input")
        output = derive("output")
    }

    class Direction internal constructor(private val key: SecretKeySpec, private val info: ByteArray) {
        private var counter = 0L

        private fun nextIv(): ByteArray {
            check(counter <= 0xffffffffL)
            return ByteBuffer.allocate(12).putLong(0L).putInt(counter++.toInt()).array()
        }

        private fun cipher(mode: Int, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, iv))
            updateAAD(info)
        }

        fun open(packet: ByteArray): ByteArray {
            require(packet.size in OVERHEAD..OVERHEAD + TerminalFrame.LIMIT)
            val iv = nextIv()
            require(packet.copyOfRange(0, iv.size).contentEquals(iv))
            return cipher(Cipher.DECRYPT_MODE, iv).doFinal(packet, iv.size, packet.size - iv.size)
        }

        fun seal(kind: Int, bytes: ByteArray = byteArrayOf()): ByteArray {
            require(kind in 0..4 && bytes.size <= TerminalFrame.LIMIT)
            val iv = nextIv()
            return iv + cipher(Cipher.ENCRYPT_MODE, iv).doFinal(byteArrayOf(kind.toByte()) + bytes)
        }
    }
}
