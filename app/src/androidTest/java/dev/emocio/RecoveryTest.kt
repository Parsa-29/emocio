package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RecoveryTest {
    @Test fun resumeAndReplayOnAndroid() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = ctx.assets.open("shipping.py").bufferedReader().use { it.readText() }
        val root = Files.createTempDirectory(ctx.cacheDir.toPath(), "trial").toFile()
        fun runner() = TrialRunner(RunStore(root), fixture)
        try {
            assertEquals(Stage.NO_SPACE, runner().prepare(0))
            assertEquals(Stage.PREPARED, runner().prepare(root.usableSpace))
            repeat(3) {
                assertEquals(Stage.APPLIED, runner().applyPatch(root.usableSpace))
                assertEquals(fixture.replace(" > ", " >= "), File(root, "shipping.py").readText())
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
