package dev.emocio

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** In-memory, single-use pairing. Elapsed time includes device sleep. */
internal class WebPairing(private val now: () -> Long) {
    private val random = SecureRandom()
    private val deadline = now() + 120000L
    private var remaining = 5
    private var pin: String? = buildString { repeat(10) { append(random.nextInt(10)) } }
    private var bearer: ByteArray? = null

    val code: String?
        @Synchronized get() {
            if (now() >= deadline) pin = null
            return pin
        }

    @Synchronized fun pair(value: String): Pair<Int, String> {
        if (bearer != null) return 409 to ""
        val expected = code ?: return 410 to ""
        if (!MessageDigest.isEqual(expected.toByteArray(), value.toByteArray())) {
            if (--remaining > 0) return 403 to ""
            pin = null
            return 410 to ""
        }
        pin = null
        val secret = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32).also(random::nextBytes))
        bearer = ("Bearer " + secret).toByteArray()
        return 200 to secret
    }

    @Synchronized fun authorized(value: String?): Boolean {
        return MessageDigest.isEqual(bearer ?: return false, value?.toByteArray() ?: return false)
    }

    @Synchronized fun revoke() {
        pin = null
        bearer?.fill(0)
        bearer = null
    }
}
