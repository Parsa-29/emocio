package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinuxLabAndroidTest {
    @Test fun readCliOnlyAndIgnoreTruncatedReport() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(ctx.cacheDir.toPath(), "lab").toFile()
        try {
            val file = File(root, "linux-lab.txt")
            file.writeText("emocio-lab-v1\nlinux=pass\ngit=pass\ndocker=pass\ncodex=cli\n")
            assertEquals(LabStatus.CLI_ONLY, LinuxLabReport.read(root, true, true)?.codex)
            assertNull(LinuxLabReport.read(root, true, false))
            file.writeText("emocio-lab-v1\nlinux=pass\n")
            assertNull(LinuxLabReport.read(root, true, true))
        } finally {
            root.deleteRecursively()
        }
    }
}
