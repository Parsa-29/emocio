package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyStore

class ProjectVariablesAndroidTest {
    @Test fun encryptedVariablesAreBoundToOneProjectAndIndependentlyRevocable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".uitest"))
        val owner = "isolation-test"
        val other = "isolation-test.tmp"
        val value = "APP_KEY=synthetic".toByteArray()
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun alias(project: String) = "emocio.variables.v1.$project"
        fun record(project: String) = context.noBackupFilesDir.resolve(alias(project))
        val projects = listOf(owner, other)
        check(projects.none { record(it).exists() || keys.containsAlias(alias(it)) })
        try {
            ProjectVariables.record(context, owner, value)
            ProjectVariables.record(context, other, "APP_KEY=second".toByteArray())
            assertNull(keys.getKey(alias(owner), null).encoded)
            record(owner).copyTo(record(other), overwrite = true)
            assertTrue(runCatching { ProjectVariables.record(context, other) }.isFailure)
            ProjectVariables.record(context, other, byteArrayOf())
            assertFalse(keys.containsAlias(alias(other)))
            assertFalse(record(other).exists())
            assertArrayEquals(value, ProjectVariables.record(context, owner))
        } finally {
            projects.forEach { ProjectVariables.record(context, it, byteArrayOf()) }
        }
    }
}
