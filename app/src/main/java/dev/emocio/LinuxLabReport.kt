package dev.emocio

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

enum class LabStatus { PASSED, FAILED, UNTESTED, CLI_ONLY, SERVER }

data class LinuxLabReport(
    val linux: LabStatus, val git: LabStatus, val docker: LabStatus, val codex: LabStatus
) {
    companion object {
        fun read(filesDir: File, debug: Boolean, virtual: Boolean): LinuxLabReport? {
            if (!debug || !virtual) return null
            val path = File(filesDir, "linux-lab.txt").toPath()
            return try {
                if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return null
                val size = Files.size(path)
                if (size !in 1L..128L) return null
                val bytes = ByteArray(size.toInt())
                DataInputStream(Files.newInputStream(path, NOFOLLOW_LINKS)).use {
                    it.readFully(bytes)
                    if (it.read() != -1) return null
                }
                parse(String(bytes, Charsets.US_ASCII))
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }

        private fun parse(text: String): LinuxLabReport? {
            val lines = text.split('\n')
            if (lines.size != 6 || lines[0] != "emocio-lab-v1" || lines[5].isNotEmpty()) return null
            fun check(name: String, line: String) = when (line) {
                "$name=pass" -> LabStatus.PASSED
                "$name=failed" -> LabStatus.FAILED
                "$name=untested" -> LabStatus.UNTESTED
                else -> null
            }
            return LinuxLabReport(
                linux = check("linux", lines[1]) ?: return null,
                git = check("git", lines[2]) ?: return null,
                docker = check("docker", lines[3]) ?: return null,
                codex = when (lines[4]) {
                    "codex=server" -> LabStatus.SERVER
                    "codex=cli" -> LabStatus.CLI_ONLY
                    "codex=failed" -> LabStatus.FAILED
                    "codex=untested" -> LabStatus.UNTESTED
                    else -> return null
                }
            )
        }
    }
}
