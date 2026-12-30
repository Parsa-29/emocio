package dev.emocio

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Device registration is separate from each browser session's ticket and encryption key. */
internal class HostedRelay(private val key: PrivateKey) {
    companion object {
        val HOST = if (BuildConfig.PRODUCTION_RELAY) "relay.emocio.dev" else "emocio-relay.example.invalid"
        private const val STORE = "AndroidKeyStore"
        private const val ALIAS = "emocio-relay-v1"

        /** Local provisioning only. The operator enrolls the public SPKI and routing ID out of band. */
        @Synchronized fun prepare(directory: File): Pair<String, HostedRelay> {
            val id = RelayIdentity.load(directory)
            val store = KeyStore.getInstance(STORE).apply { load(null) }
            if (!store.containsAlias(ALIAS)) {
                val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
                    initialize(spec)
                    generateKeyPair()
                }
            }
            val key = store.getKey(ALIAS, null) as PrivateKey
            check(key.encoded == null)
            val spki = store.getCertificate(ALIAS).publicKey.encoded
            val path = File(directory, "relay-public.der").toPath()
            if (Files.notExists(path) || Files.size(path) != spki.size.toLong() ||
                !Files.readAllBytes(path).contentEquals(spki)) {
                val temp = Files.createTempFile(directory.toPath(), "relay-public-", ".tmp")
                try {
                    Files.write(temp, spki)
                    Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
            return id to HostedRelay(key)
        }
    }

    fun sign(id: String, challenge: String, digest: ByteArray, host: String = HOST): String {
        require(host == HOST || host == "relay.emocio.dev" ||
            ((BuildConfig.DEVICE_ENROLLMENT || (BuildConfig.INSTALLER_LAB && BuildConfig.PRODUCTION_RELAY)) &&
                host == "download.emocio.dev"))
        require(SealedCrypto.canonical(id, 16) && SealedCrypto.canonical(challenge, 32) && digest.size == 32)
        val message = "Emocio/open/v1\n$host\n$id\n$challenge\n${SealedCrypto.encode(digest)}"
        return signature(message)
    }

    /** Bind the full offer and its purpose. A QR proof cannot authorize unattended access. */
    fun signOffer(id: String, challenge: String, path: String, body: ByteArray): String {
        require(SealedCrypto.canonical(id, 16) && SealedCrypto.canonical(challenge, 32))
        require(path == "open" || path == "auto")
        val digest = SealedCrypto.encode(MessageDigest.getInstance("SHA-256").digest(body))
        return signature("Emocio/open/v2\nrelay.emocio.dev\n$id\n$challenge\n$path\n$digest")
    }

    private fun signature(message: String): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(key)
        signer.update(message.toByteArray())
        return SealedCrypto.encode(signer.sign())
    }
}
