package dev.emocio

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64

/** Non-secret routing ID. Pairing secrets never go in this directory. */
internal object RelayIdentity {
    fun present(directory: File): Boolean {
        val id = File(directory, "relay-id")
        return Files.isRegularFile(id.toPath(), NOFOLLOW_LINKS) && id.length() == 16L
    }

    @Synchronized fun load(directory: File): String {
        val path = File(directory, "relay-id").toPath()
        if (Files.notExists(path, NOFOLLOW_LINKS)) {
            val tmp = Files.createTempFile(directory.toPath(), "relay-", ".tmp")
            try {
                Files.write(tmp, ByteArray(16).also(SecureRandom()::nextBytes))
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
        check(present(directory))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Files.readAllBytes(path))
    }

    fun address(id: String, hosted: Boolean = false, labBase: String = BuildConfig.LAB_BROWSER_BASE,
                managed: Boolean = false): String {
        require(SealedCrypto.canonical(id, 16) && (!managed || hosted))
        if (BuildConfig.PRODUCTION_RELAY) {
            check(hosted)
            return "https://app.emocio.dev/d/$id"
        }
        val pinnedLab = "https://127.0.0.1:19444/d/"
        return when {
            !hosted -> {
                check(labBase.isNotEmpty())
                require(labBase == pinnedLab)
                pinnedLab + id
            }
            managed && BuildConfig.ENROLLMENT_LAB -> pinnedLab + id
            else -> "https://emocio.example.invalid/d/$id"
        }
    }
}
