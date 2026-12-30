package dev.emocio

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64

/** Non-secret routing ID. Pairing secrets never go in this directory. */
internal object RelayIdentity {
    @Synchronized fun load(directory: File): String {
        val path = File(directory, "relay-id").toPath()
        if (Files.notExists(path)) {
            val tmp = Files.createTempFile(directory.toPath(), "relay-", ".tmp")
            try {
                Files.write(tmp, ByteArray(16).also(SecureRandom()::nextBytes))
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
        check(Files.size(path) == 16L)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Files.readAllBytes(path))
    }

    fun address(id: String, hosted: Boolean = false, labBase: String = BuildConfig.LAB_BROWSER_BASE,
                managed: Boolean = false) =
        when {
            !hosted -> labBase.also { check(it.isNotEmpty()) } + id
            managed && BuildConfig.ENROLLMENT_LAB -> "https://127.0.0.1:19444/d/$id"
            BuildConfig.PRODUCTION_RELAY -> "https://app.emocio.dev/d/$id"
            else -> "https://emocio.example.invalid/d/$id"
        }
}
