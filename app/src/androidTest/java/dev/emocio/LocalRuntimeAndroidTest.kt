package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalRuntimeAndroidTest {
    @Test fun offlineRuntimeIncludedOnTheLabEmulator() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.getString(R.string.local_install).isNotBlank())
        assertTrue(context.assets.list("runtime")!!.contains("manifest.txt"))
        val native = File(context.applicationInfo.nativeLibraryDir)
        for (name in listOf("libloader.so", "libqemu.so", "liblaunch.so")) {
            assertTrue(name, File(native, name).canExecute())
        }
    }
}
