package dev.emocio

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKey

/** One immutable slot order per relay opening. Only the challenge and ticket digests reach the relay. */
internal class TrustOffer(id: String, keys: List<SecretKey>) {
    private val nonce = ByteArray(32).also(SecureRandom()::nextBytes)
    private val prefix = "Emocio/trust/v1/$id/${SealedCrypto.encode(nonce)}/"
    private val proofs = ArrayList<ByteArray>()
    private val sessions = ArrayList<ByteArray>()

    init {
        require(keys.size <= TrustedDevices.LIMIT)
        for (key in keys) {
            fun sign(label: String) = Mac.getInstance("HmacSHA256").run {
                init(key)
                doFinal((prefix + label).toByteArray())
            }
            val ticket = sign("ticket")
            proofs.add(MessageDigest.getInstance("SHA-256").digest(ticket))
            ticket.fill(0)
            sessions.add(sign("key"))
        }
    }

    fun appendTo(qr: ByteArray): ByteArray =
        if (proofs.isEmpty()) qr else proofs.fold(qr + nonce) { body, digest -> body + digest }

    fun session(slot: Int): ByteArray = sessions[slot - 1]

    fun clear() = sessions.forEach { it.fill(0) }
}
