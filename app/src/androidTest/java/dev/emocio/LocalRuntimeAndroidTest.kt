package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalRuntimeAndroidTest {
    @Test fun privateWorkspaceCreatedOnlyOnce() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.nio.file.Files.createTempDirectory(ctx.noBackupFilesDir.toPath(), "workspace-test").toFile()
        try {
            val data = "abc".toByteArray()
            val packed = java.io.ByteArrayOutputStream()
            java.util.zip.GZIPOutputStream(packed).use { it.write(data) }
            val manifest = listOf("Image", "initrd", "linux.ext4", "workspace.ext4").joinToString("\n") {
                "$it 3 ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            }
            val files = RuntimeFiles(root) { Long.MAX_VALUE }
            files.install(manifest, { packed.toByteArray().inputStream() }) {}
            val disk = File(root, "workspace.ext4")
            disk.writeText("abc".reversed())
            files.install(manifest, { error("must preserve workspace") }) {}
            org.junit.Assert.assertEquals("cba", disk.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun runtimeIncludedOnTheLabEmulator() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.getString(R.string.local_install).isNotBlank())
        assertTrue(context.assets.list("runtime")!!.contains("manifest.txt"))
        val native = File(context.applicationInfo.nativeLibraryDir)
        for (name in listOf("libloader.so", "libqemu.so", "liblaunch.so")) {
            assertTrue(name, File(native, name).canExecute())
        }
    }
}
