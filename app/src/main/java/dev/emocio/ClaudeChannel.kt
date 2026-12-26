package dev.emocio

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Fixed private ports and distinct handshakes, also defined in lab/linux/claude_sync.py.
internal enum class LoginProfile(val id: String, val socket: String, val port: Int, val hello: Char) {
    SHELL("claude", "auth.sock", 3, 'C'),
    STUDIO_CLAUDE("studio-claude", "auth4.sock", 4, 'A'),
    STUDIO_CODEX("studio-codex", "auth5.sock", 5, 'X');

    val alias = "emocio-$id-v1"
    val purpose = "dev.emocio/$id/v1".toByteArray()
}

internal object ClaudeEnvelope {
    const val LIMIT = 65536
    private const val IV = 12
    private const val TAG = 16
    const val MAX_SIZE = IV + TAG + LIMIT

    fun seal(key: SecretKey, data: ByteArray, profile: LoginProfile = LoginProfile.SHELL): ByteArray {
        require(data.size <= LIMIT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV)
        cipher.updateAAD(profile.purpose)
        return cipher.iv + cipher.doFinal(data)
    }

    fun open(key: SecretKey, data: ByteArray, profile: LoginProfile = LoginProfile.SHELL): ByteArray {
        require(data.size in IV + TAG..MAX_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, data, 0, IV))
        cipher.updateAAD(profile.purpose)
        return cipher.doFinal(data, IV, data.size - IV)
    }
}

/** Dedicated virtio port. Never multiplex secrets with the PTY, console or networking. */
internal object ClaudeChannel {
    fun exchange(source: InputStream, sink: OutputStream, initial: ByteArray?,
                 finish: () -> Boolean = { false }, persist: (ByteArray) -> Boolean) {
        val input = DataInputStream(source)
        val output = DataOutputStream(sink)
        try {
            output.writeInt(initial?.size ?: -1)
            if (initial != null) output.write(initial)
            output.flush()
        } finally {
            initial?.fill(0)
        }
        if (initial == null) return
        while (true) {
            val high = input.read()
            if (high < 0) return
            val size = (high shl 24) or (input.readUnsignedByte() shl 16) or input.readUnsignedShort()
            if (size == -2) {
                output.writeBoolean(finish())
                output.flush()
                return
            }
            if (size !in 0..ClaudeEnvelope.LIMIT) throw IOException("Invalid credential frame")
            val bytes = ByteArray(size)
            val accepted = try {
                input.readFully(bytes)
                persist(bytes)
            } finally {
                bytes.fill(0)
            }
            output.writeBoolean(accepted)
            output.flush()
            if (!accepted) return
        }
    }
}
