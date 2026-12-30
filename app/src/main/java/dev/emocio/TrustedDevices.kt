package dev.emocio

import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** Keystore aliases are the device list, so a revoked entry has no second copy. */
internal object TrustedDevices {
    const val LIMIT = 5
    private val prefix = if (BuildConfig.DEVICE_ENROLLMENT) "emocio-managed-trust-v1-" else "emocio-lab-trust-v1-"
    private val valid = Regex("[0-9A-F]{12}")

    fun fingerprint(seed: ByteArray): String {
        require(seed.size == 32)
        return MessageDigest.getInstance("SHA-256").digest(seed).take(6)
            .joinToString("") { "%02X".format(Locale.ROOT, it) }
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun alias(id: String): String {
        require(valid.matches(id))
        return prefix + id
    }

    private fun devices(store: KeyStore) = store.aliases().asSequence()
        .filter { it.startsWith(prefix) }
        .map { it.removePrefix(prefix) }
        .filter(valid::matches)
        .sorted()
        .toList()

    @Synchronized fun list(): List<String> = devices(store())

    @Synchronized fun key(id: String): SecretKey =
        store().getKey(alias(id), null) as SecretKey

    @Synchronized fun add(seed: ByteArray): String {
        val id = fingerprint(seed)
        val name = alias(id)
        val store = store()
        check(!store.containsAlias(name) && devices(store).size < LIMIT)
        val secret = SecretKeySpec(seed, KeyProperties.KEY_ALGORITHM_HMAC_SHA256)
        val protection = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256).build()
        store.setEntry(name, KeyStore.SecretKeyEntry(secret), protection)
        return id
    }

    @Synchronized fun remove(id: String) {
        val name = alias(id)
        val store = store()
        store.deleteEntry(name)
        check(!store.containsAlias(name))
    }
}
