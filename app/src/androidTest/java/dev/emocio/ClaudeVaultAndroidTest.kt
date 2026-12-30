package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyStore
import java.io.File

class ClaudeVaultAndroidTest {
    @Test fun copiedShellLoginCannotRestoreIntoTheStudioClaudeProfile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".uitest"))
        val shell = LoginProfile.SHELL
        val studio = LoginProfile.STUDIO_CLAUDE
        val sample = "synthetic-login".toByteArray()
        val profiles = listOf(shell, studio)
        check(profiles.all { ClaudeVault.status(context, it) == ClaudeStatus.OFF })
        try {
            for (profile in profiles) assertTrue(ClaudeVault.configure(context, true, profile))
            assertTrue(ClaudeVault.begin(context, shell)!!.isEmpty())
            assertTrue(ClaudeVault.store(context, sample, shell))
            assertTrue(ClaudeVault.finish(context, shell))
            val root = context.noBackupFilesDir
            root.resolve("claude.v1").copyTo(root.resolve("studio-claude.v1"), overwrite = true)
            assertNull(ClaudeVault.begin(context, studio))
            assertEquals(ClaudeStatus.ERROR, ClaudeVault.status(context, studio))
            assertArrayEquals(sample, ClaudeVault.load(context, shell))
        } finally {
            for (profile in profiles) assertTrue(ClaudeVault.configure(context, false, profile))
        }
    }

    @Test fun studioProfilesRequireIndependentConsentAndFinalCheckpoints() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".uitest"))
        val a = LoginProfile.STUDIO_CLAUDE
        val b = LoginProfile.STUDIO_CODEX
        val fake = "emocio-test-only".toByteArray()
        for (profile in LoginProfile.entries) assertEquals(ClaudeStatus.OFF, ClaudeVault.status(context, profile))
        try {
            assertTrue(ClaudeVault.configure(context, true, a))
            assertNull(ClaudeVault.begin(context, b))
            assertTrue(ClaudeVault.configure(context, true, b))
            for (profile in listOf(a, b)) {
                assertTrue(ClaudeVault.begin(context, profile)!!.isEmpty())
                assertTrue(ClaudeVault.store(context, fake, profile))
                assertNull(ClaudeVault.load(context, profile))
            }
            // Only Codex sent a clean final checkpoint.
            assertTrue(ClaudeVault.finish(context, b))
            assertNull(ClaudeVault.begin(context, a))
            assertEquals(ClaudeStatus.ERROR, ClaudeVault.status(context, a))
            assertTrue(ClaudeVault.configure(context, false, a))
            assertArrayEquals(fake, ClaudeVault.begin(context, b))
            assertTrue(ClaudeVault.store(context, byteArrayOf(), b))
            assertTrue(ClaudeVault.finish(context, b))
            assertEquals(ClaudeStatus.EMPTY, ClaudeVault.status(context, b))
            val record = File(context.noBackupFilesDir, "studio-codex.v1")
            record.writeBytes(record.readBytes().dropLast(1).toByteArray())
            assertNull(ClaudeVault.begin(context, b))
            assertEquals(ClaudeStatus.ERROR, ClaudeVault.status(context, b))
            assertEquals(ClaudeStatus.OFF, ClaudeVault.status(context))
        } finally {
            for (profile in listOf(a, b)) assertTrue(ClaudeVault.configure(context, false, profile))
        }
    }

    @Test fun optInReopenLogoutCorruptionAndForget() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".uitest"))
        val fake = "emocio-auth-test-only".toByteArray()
        val file = File(context.noBackupFilesDir, "claude.v1")
        assertEquals(ClaudeStatus.OFF, ClaudeVault.status(context))
        assertNull(ClaudeVault.load(context))
        assertFalse(ClaudeVault.store(context, fake))
        try {
            assertTrue(ClaudeVault.configure(context, true))
            assertEquals(ClaudeStatus.EMPTY, ClaudeVault.status(context))
            assertTrue(ClaudeVault.begin(context)!!.isEmpty())
            assertTrue(ClaudeVault.store(context, fake))
            assertNull(ClaudeVault.load(context))
            assertNull(ClaudeVault.begin(context))
            assertTrue(ClaudeVault.finish(context))
            assertEquals(ClaudeStatus.SAVED, ClaudeVault.status(context))
            assertFalse(file.readBytes().decodeToString().contains(fake.decodeToString()))
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            assertNull(store.getKey("emocio-claude-v1", null).encoded)
            assertArrayEquals(fake, ClaudeVault.load(context))
            assertArrayEquals(fake, ClaudeVault.begin(context))
            assertTrue(ClaudeVault.store(context, ByteArray(0)))
            assertTrue(ClaudeVault.finish(context))
            assertEquals(ClaudeStatus.EMPTY, ClaudeVault.status(context))
            assertTrue(ClaudeVault.load(context)!!.isEmpty())
            assertTrue(ClaudeVault.begin(context)!!.isEmpty())
            assertTrue(ClaudeVault.store(context, fake))
            assertTrue(ClaudeVault.finish(context))
            file.writeBytes(file.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            assertNull(ClaudeVault.load(context))
            assertEquals(ClaudeStatus.ERROR, ClaudeVault.status(context))
        } finally {
            assertTrue(ClaudeVault.configure(context, false))
        }
        assertFalse(file.exists())
        assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias("emocio-claude-v1"))
        assertFalse(ClaudeVault.store(context, fake))
    }
}
