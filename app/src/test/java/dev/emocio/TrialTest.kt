package dev.emocio

import java.io.File
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val SOURCE = "def shipping_fee(total):\n    return 0 if total > 10000 else 500\n"
private const val FREE = 5_000_000L

class TrialTest {
    @get:Rule val temp = TemporaryFolder()
    private val box get() = File(temp.root, "sample")
    private val file get() = File(box, "shipping.py")
    private fun runner() = TrialRunner(RunStore(box), SOURCE)

    @Test fun availableMemoryNeverRoundsUpToTheInstallationThreshold() {
        val minimum = 1536L * 1048576L
        check(DeviceCheck.availableRam(minimum - 1, Locale.US) == "1535 MiB")
        check(DeviceCheck.availableRam(minimum, Locale.US) == "1536 MiB")
        check(DeviceCheck.availableRam(3L * 1073741824, Locale.US) == "3.0 GiB")
    }

    @Test fun recognizeEmulatorAndRemainUnverified() {
        check(DeviceCheck.isVirtual("ranchu", "sdk_gphone64_arm64", "google/sdk_gphone64"))
        check(DeviceCheck.isVirtual("goldfish", "sdk", "generic"))
        check(!DeviceCheck.isVirtual("tensor", "Pixel 6", "google/oriole"))
        check(DeviceCheck.agentStatus == AgentStatus.UNTESTED)
    }

    @Test fun missingOrInsufficientStorageNeverPasses() {
        check(!DeviceCheck.canRunSample(null))
        check(!DeviceCheck.canRunSample(30))
        check(DeviceCheck.canRunSample(FREE))
    }

    @Test fun tinyStorageDoesNotRoundToZeroGiB() {
        check(DeviceCheck.displayBytes(1024 * 1024L, Locale.US) == "1.0 MiB")
        check(DeviceCheck.displayBytes(512, Locale.US) == "512 B")
    }

    @Test fun cleanInstallHasNoTrial() {
        check(runner().state() == Stage.EMPTY)
    }

    @Test fun lowSpaceNeverCreatesASample() {
        check(runner().prepare(30) == Stage.NO_SPACE)
        check(!file.exists())
    }

    @Test fun prepareCopiesOnlyTheKnownFixture() {
        check(runner().prepare(FREE) == Stage.PREPARED)
        check(file.readText() == SOURCE)
    }

    @Test fun aNewProcessCanRecoverTheUnpatchedState() {
        runner().prepare(FREE)
        check(runner().state() == Stage.PREPARED)
        check(runner().applyPatch(30) == Stage.NO_SPACE)
        check(file.readText() == SOURCE)
    }

    @Test fun aPartialWriteNeverBecomesTheResult() {
        runner().prepare(FREE)
        File(box, "shipping.tmp").writeText("def shipp")
        check(runner().state() == Stage.PREPARED)
        check(file.readText() == SOURCE)
        check(runner().applyPatch(FREE) == Stage.APPLIED)
        check(!File(box, "shipping.tmp").exists())
    }

    @Test fun oneCorrectionChangesOnlyTheBoundary() {
        runner().prepare(FREE)
        check(runner().applyPatch(FREE) == Stage.APPLIED)
        check(file.readText() == SOURCE.replace("> 10000", ">= 10000"))
    }

    @Test fun replayNeverRewritesTheResult() {
        runner().prepare(FREE)
        runner().applyPatch(FREE)
        check(file.setLastModified(1_600_000_000_000))
        val stamp = file.lastModified()
        repeat(3) {
            check(runner().prepare(FREE) == Stage.APPLIED)
            check(runner().applyPatch(FREE) == Stage.APPLIED)
        }
        check(file.lastModified() == stamp)
    }

    @Test fun anUnknownFileIsNotOverwritten() {
        runner().prepare(FREE)
        file.writeText("return 0")
        check(runner().state() == Stage.CONFLICT)
        check(runner().prepare(FREE) == Stage.CONFLICT)
        check(runner().applyPatch(FREE) == Stage.CONFLICT)
        check(file.readText() == "return 0")
    }

    @Test fun patchBeforePreparationCannotReportSuccess() {
        check(runner().applyPatch(FREE) == Stage.EMPTY)
        check(!file.exists())
    }
}
