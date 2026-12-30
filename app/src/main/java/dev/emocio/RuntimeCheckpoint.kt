package dev.emocio

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal enum class RecoveryMode { INSTALL, UPDATE, TERMINAL }
internal data class TerminalDisk(val device: Long, val inode: Long, val size: Long)

/** One foreground retry after process loss. Neither the manual setup hint nor the
 * presence of a disk alone authorizes startup. Never persist input or relay state. */
internal class RuntimeCheckpoint(private val root: File) {
    private val path = root.resolve("resume-v1")
    private var disabled = false

    private fun identity(disk: TerminalDisk?) =
        if (disk == null) "-" else "${disk.device}:${disk.inode}:${disk.size}"

    // Only the session worker writes, but Stop can arrive during either write.
    fun arm(mode: RecoveryMode, boot: Int, elapsed: Long, disk: TerminalDisk?) {
        if (boot < 0 || (disk == null && mode != RecoveryMode.INSTALL)) return
        val temp = root.resolve("resume-v1.new")
        val record = "$mode $boot $elapsed ${identity(disk)}"
        runCatching {
            temp.outputStream().use { it.write(record.toByteArray()); it.fd.sync() }
            synchronized(this) {
                if (disabled) temp.delete()
                else Files.move(temp.toPath(), path.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            }
        }.onFailure { clear() }
    }

    @Synchronized fun clear() {
        disabled = true
        path.delete()
    }

    fun take(boot: Int, elapsed: Long, disk: TerminalDisk?, setup: RestartSetup?, installed: Boolean): RecoveryMode? {
        if (!Files.isRegularFile(path.toPath(), NOFOLLOW_LINKS)) return null
        val record = runCatching { if (path.length() in 1..128L) path.readText() else null }.getOrNull()
        if (!path.delete() || record == null || boot < 0) return null
        val fields = record.split(' ')
        if (fields.size != 4 || fields[1] != boot.toString() || fields[3] != identity(disk)) return null
        val since = fields[2].toLongOrNull() ?: return null
        if (since < 0 || since > elapsed || elapsed - since > 24 * 3600_000L) return null
        return when (fields[0]) {
            "INSTALL" -> RecoveryMode.INSTALL.takeIf { setup == RestartSetup.INSTALL && (!installed || disk != null) }
            "UPDATE" -> RecoveryMode.UPDATE.takeIf { setup == RestartSetup.UPDATE && installed && disk != null }
            "TERMINAL" -> RecoveryMode.TERMINAL.takeIf { installed && disk != null }
            else -> null
        }
    }
}
