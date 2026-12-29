package dev.emocio

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal enum class RestartSetup { INSTALL, UPDATE }

/** A hint for the next explicit launch. Never a command or proof of enrollment. */
internal class SetupJournal(private val root: File) {
    private val path = root.resolve("pending-setup")
    fun pending(): RestartSetup? = runCatching {
        if (!path.isFile || path.length() !in 6L..7L) null else RestartSetup.valueOf(path.readText())
    }.getOrNull()

    fun begin(update: Boolean) {
        val next = if (update) RestartSetup.UPDATE else RestartSetup.INSTALL
        val temp = root.resolve("pending-setup.new")
        temp.outputStream().use { it.write(next.name.toByteArray()); it.fd.sync() }
        Files.move(temp.toPath(), path.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    fun clear() { path.delete() }
}

internal class TemporaryOutage : IOException()

internal fun <T> retryTransfer(wait: (Long) -> Unit, transfer: () -> T): T {
    var attempt = 0
    while (true) {
        try {
            return transfer()
        } catch (error: IOException) {
            if (attempt >= 2 || !(error is EOFException || error is SocketException ||
                error is SocketTimeoutException || error is UnknownHostException ||
                error is TemporaryOutage)) throw error
            wait(if (attempt++ == 0) 1000L else 3000L)
        }
    }
}

internal fun httpFailure(status: Int): IOException = when (status) {
    401, 403 -> InstallError("access")
    408, 502, 503, 504 -> TemporaryOutage()
    else -> InstallError("download")
}
