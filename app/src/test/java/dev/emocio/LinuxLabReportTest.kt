package dev.emocio

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val SUCCESS = "emocio-lab-v1\nlinux=pass\ngit=pass\ndocker=pass\ncodex=cli\n"

class LinuxLabReportTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "linux-lab.txt")
    private fun read(debug: Boolean = true, virtual: Boolean = true) =
        LinuxLabReport.read(temp.root, debug, virtual)

    @Test fun successfulChecksOnlyConfirmTheCodexCli() {
        file.writeText(SUCCESS)
        assertEquals(
            LinuxLabReport(LabStatus.PASSED, LabStatus.PASSED, LabStatus.PASSED, LabStatus.CLI_ONLY),
            read()
        )
        assertEquals(AgentStatus.UNTESTED, DeviceCheck.agentStatus)
        assertEquals(SUCCESS, file.readText())
    }

    @Test fun refreshKeepsFailedAndUntestedChecksDistinct() {
        file.writeText(SUCCESS)
        assertEquals(LabStatus.CLI_ONLY, read()?.codex)
        file.writeText("emocio-lab-v1\nlinux=pass\ngit=failed\ndocker=untested\ncodex=failed\n")
        assertEquals(
            LinuxLabReport(LabStatus.PASSED, LabStatus.FAILED, LabStatus.UNTESTED, LabStatus.FAILED),
            read()
        )
        file.writeText("emocio-lab-v1\nlinux=failed\ngit=untested\ndocker=failed\ncodex=untested\n")
        assertEquals(
            LinuxLabReport(LabStatus.FAILED, LabStatus.UNTESTED, LabStatus.FAILED, LabStatus.UNTESTED),
            read()
        )
        file.writeText("")
        assertNull(read())
    }

    @Test fun serverHandshakeDoesNotConfirmModelAccess() {
        file.writeText(SUCCESS.replace("codex=cli", "codex=server"))
        assertEquals(LabStatus.SERVER, read()?.codex)
        assertEquals(AgentStatus.UNTESTED, DeviceCheck.agentStatus)
    }

    @Test fun noReportIsTheDefault() {
        assertNull(read())
        check(!file.exists())
        assertEquals(AgentStatus.UNTESTED, DeviceCheck.agentStatus)
    }

    @Test fun physicalDevicesIgnoreEvenValidReports() {
        file.writeText(SUCCESS)
        assertNull(read(virtual = false))
    }

    @Test fun nonDebugBuildsIgnoreEvenValidReports() {
        file.writeText(SUCCESS)
        assertNull(read(debug = false))
    }

    @Test fun malformedMissingOrExtraFieldsInvalidateTheWholeReport() {
        listOf(
            SUCCESS.replace("v1", "v2"),
            SUCCESS.replace("git=pass\n", ""),
            SUCCESS.replace("git=pass", "linux=pass"),
            SUCCESS.replace("git=pass\ndocker=pass", "docker=pass\ngit=pass"),
            SUCCESS.replace("git=pass", "git=cli"),
            SUCCESS.replace("linux=pass", "linux=PASS"),
            SUCCESS.replace("docker=pass", "docker=pass "),
            SUCCESS.replace("codex=cli", "codex=pass"),
            SUCCESS.replace("codex=cli", "codex=ready"),
            SUCCESS.replace("\n", "\r\n"),
            SUCCESS.replace("pass", "páss"),
            SUCCESS.dropLast(1),
            SUCCESS + "\n",
            SUCCESS + "extra=pass\n",
            SUCCESS + "\u0000",
            SUCCESS + "x".repeat(4096)
        ).forEachIndexed { index, contents ->
            file.writeText(contents)
            assertNull("Invalid report $index", read())
        }
    }

    @Test fun ignoresDirectoriesAndLinks() {
        check(file.mkdir())
        assertNull(read())
        check(file.delete())
        val target = temp.newFile().apply { writeText(SUCCESS) }
        Files.createSymbolicLink(file.toPath(), target.toPath())
        assertNull(read())
    }
}
