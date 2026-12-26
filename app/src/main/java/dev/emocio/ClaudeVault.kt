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
    private fun file(context: Context, profile: LoginProfile) = File(context.noBackupFilesDir, "${profile.id}.v1")
    private fun pending(context: Context, profile: LoginProfile) = File(context.noBackupFilesDir, "${profile.id}.v1.pending")
    private fun keys() = KeyStore.getInstance(PROVIDER).apply { load(null) }
    private fun key(profile: LoginProfile) = keys().getKey(profile.alias, null) as SecretKey
    private fun read(record: File, profile: LoginProfile): ByteArray {
        check(record.isFile && record.length() <= ClaudeEnvelope.MAX_SIZE)
        return ClaudeEnvelope.open(key(profile), record.readBytes(), profile)
    }

    private fun write(record: File, secret: SecretKey, data: ByteArray, profile: LoginProfile) {
        val encrypted = ClaudeEnvelope.seal(secret, data, profile)
        val temp = File(record.parentFile, "${profile.id}.v1.new")
        try {
            FileOutputStream(temp).use { it.write(encrypted); it.fd.sync() }
            Files.move(temp.toPath(), record.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    @Synchronized fun status(context: Context, profile: LoginProfile = LoginProfile.SHELL): ClaudeStatus = try {
        val record = file(context, profile)
        if (pending(context, profile).exists()) ClaudeStatus.ERROR
        else if (!record.exists()) ClaudeStatus.OFF else {
            val contents = read(record, profile)
            val state = if (contents.isEmpty()) ClaudeStatus.EMPTY else ClaudeStatus.SAVED
            contents.fill(0)
            state
        }
    } catch (_: Exception) { ClaudeStatus.ERROR }

    @Synchronized fun configure(context: Context, enabled: Boolean, profile: LoginProfile = LoginProfile.SHELL): Boolean {
        if (LocalRuntime.state.serviceActive) return false
        return try {
            val record = file(context, profile)
            if (enabled) {
                if (pending(context, profile).exists()) return false
                if (record.exists()) return status(context, profile) != ClaudeStatus.ERROR
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
                generator.init(KeyGenParameterSpec.Builder(profile.alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                write(record, generator.generateKey(), ByteArray(0), profile)
            } else {
                keys().deleteEntry(profile.alias)
                Files.deleteIfExists(record.toPath())
                Files.deleteIfExists(pending(context, profile).toPath())
                Files.deleteIfExists(File(record.parentFile, "${profile.id}.v1.new").toPath())
            }
            true
        } catch (_: Exception) { false }
    }

    @Synchronized fun load(context: Context, profile: LoginProfile = LoginProfile.SHELL): ByteArray? = try {
        file(context, profile).takeIf { it.exists() && !pending(context, profile).exists() }?.let { read(it, profile) }
    } catch (_: Exception) { null }

    // A dropped acknowledgement can leave the host with an old login after guest logout.
    // While mounted there is deliberately no restorable record. Only a clean final
    // checkpoint permits reuse. A crash requires explicit deletion and re-enrollment.
    @Synchronized fun begin(context: Context, profile: LoginProfile = LoginProfile.SHELL): ByteArray? {
        val data = load(context, profile) ?: return null
        return try {
            Files.move(file(context, profile).toPath(), pending(context, profile).toPath(), StandardCopyOption.ATOMIC_MOVE)
            data
        } catch (_: Exception) { data.fill(0); null }
    }

    @Synchronized fun finish(context: Context, profile: LoginProfile = LoginProfile.SHELL): Boolean = try {
        Files.move(pending(context, profile).toPath(), file(context, profile).toPath(), StandardCopyOption.ATOMIC_MOVE)
        true
    } catch (_: Exception) { false }

    @Synchronized fun store(context: Context, data: ByteArray, profile: LoginProfile = LoginProfile.SHELL): Boolean {
        val record = pending(context, profile)
        if (!record.exists()) return false
        return try {
            write(record, key(profile), data, profile)
            true
        } catch (_: Exception) {
            // A failed update (especially logout) must not restore an older token on next boot.
            runCatching { keys().deleteEntry(profile.alias) }
            false
        }
    }
}

internal class ClaudeConnection(private val context: Context, private val path: File, private val profile: LoginProfile) : Closeable {
    private val closed = AtomicBoolean()
    @Volatile private var socket: LocalSocket? = null
    private var worker: Thread? = null

    fun start() {
        worker = thread(name = "login-${profile.port}", isDaemon = true) {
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
                        if (closed.get() || endpoint.inputStream.read() != profile.hello.code) return@thread
                        ClaudeChannel.exchange(endpoint.inputStream, endpoint.outputStream,
                            ClaudeVault.begin(context, profile), { !closed.get() && ClaudeVault.finish(context, profile) }
                        ) { data -> !closed.get() && ClaudeVault.store(context, data, profile) }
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
