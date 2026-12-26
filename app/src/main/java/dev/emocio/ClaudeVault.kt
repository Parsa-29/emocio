package dev.emocio

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.concurrent.thread

internal enum class ClaudeStatus { OFF, EMPTY, SAVED, ERROR }

/** Absent means disabled. An authenticated empty record means enabled without a login. */
internal object ClaudeVault {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "emocio-claude-v1"
    private fun file(context: Context) = File(context.noBackupFilesDir, "claude.v1")
    private fun pending(context: Context) = File(context.noBackupFilesDir, "claude.v1.pending")
    private fun keys() = KeyStore.getInstance(PROVIDER).apply { load(null) }
    private fun key() = keys().getKey(ALIAS, null) as SecretKey
    private fun read(record: File): ByteArray {
        check(record.isFile && record.length() <= ClaudeEnvelope.MAX_SIZE)
        return ClaudeEnvelope.open(key(), record.readBytes())
    }

    private fun write(record: File, secret: SecretKey, data: ByteArray) {
        val encrypted = ClaudeEnvelope.seal(secret, data)
        val temp = File(record.parentFile, "claude.v1.new")
        try {
            FileOutputStream(temp).use { it.write(encrypted); it.fd.sync() }
            Files.move(temp.toPath(), record.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    @Synchronized fun status(context: Context): ClaudeStatus = try {
        val record = file(context)
        if (pending(context).exists()) ClaudeStatus.ERROR
        else if (!record.exists()) ClaudeStatus.OFF else {
            val contents = read(record)
            val state = if (contents.isEmpty()) ClaudeStatus.EMPTY else ClaudeStatus.SAVED
            contents.fill(0)
            state
        }
    } catch (_: Exception) { ClaudeStatus.ERROR }

    @Synchronized fun configure(context: Context, enabled: Boolean): Boolean {
        if (LocalRuntime.state.serviceActive) return false
        return try {
            val record = file(context)
            if (enabled) {
                if (pending(context).exists()) return false
                if (record.exists()) return status(context) != ClaudeStatus.ERROR
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
                generator.init(KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                write(record, generator.generateKey(), ByteArray(0))
            } else {
                keys().deleteEntry(ALIAS)
                Files.deleteIfExists(record.toPath())
                Files.deleteIfExists(pending(context).toPath())
                Files.deleteIfExists(File(record.parentFile, "claude.v1.new").toPath())
            }
            true
        } catch (_: Exception) { false }
    }

    @Synchronized fun load(context: Context): ByteArray? = try {
        file(context).takeIf { it.exists() && !pending(context).exists() }?.let(::read)
    } catch (_: Exception) { null }

    // A dropped acknowledgement can leave the host with an old login after guest logout.
    // While mounted there is deliberately no restorable record. Only a clean final
    // checkpoint permits reuse. A crash requires explicit deletion and re-enrollment.
    @Synchronized fun begin(context: Context): ByteArray? {
        val data = load(context) ?: return null
        return try {
            Files.move(file(context).toPath(), pending(context).toPath(), StandardCopyOption.ATOMIC_MOVE)
            data
        } catch (_: Exception) { data.fill(0); null }
    }

    @Synchronized fun finish(context: Context): Boolean = try {
        Files.move(pending(context).toPath(), file(context).toPath(), StandardCopyOption.ATOMIC_MOVE)
        true
    } catch (_: Exception) { false }

    @Synchronized fun store(context: Context, data: ByteArray): Boolean {
        val record = pending(context)
        if (!record.exists()) return false
        return try {
            write(record, key(), data)
            true
        } catch (_: Exception) {
            // A failed update (especially logout) must not restore an older token on next boot.
            runCatching { keys().deleteEntry(ALIAS) }
            false
        }
    }
}

internal class ClaudeConnection(private val context: Context, private val path: File) : Closeable {
    private val closed = AtomicBoolean()
    @Volatile private var socket: LocalSocket? = null
    private var worker: Thread? = null

    fun start() {
        worker = thread(name = "Claude-private", isDaemon = true) {
            val address = LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM)
            try {
                repeat(500) {
                    if (closed.get()) return@thread
                    LocalSocket().use { endpoint ->
                        socket = endpoint
                        try {
                            endpoint.connect(address)
                        } catch (_: IOException) {
                            Thread.sleep(100)
                            return@use
                        }
                        if (closed.get() || endpoint.inputStream.read() != 0x43) return@thread
                        ClaudeChannel.exchange(endpoint.inputStream, endpoint.outputStream,
                            ClaudeVault.begin(context), { !closed.get() && ClaudeVault.finish(context) }
                        ) { data -> !closed.get() && ClaudeVault.store(context, data) }
                        return@thread
                    }
                }
            } catch (_: IOException) {
                // No credential data or transport errors on the log/terminal channel.
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                socket = null
            }
        }
    }

    override fun close() {
        closed.set(true)
        socket?.let {
            runCatching { it.shutdownInput() }
            runCatching { it.shutdownOutput() }
            runCatching { it.close() }
        }
        worker?.interrupt()
        try { worker?.join(1500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }
}
