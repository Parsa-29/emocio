package dev.emocio

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RelayIdentityTest {
    @get:Rule val folders = TemporaryFolder()

    @Test fun persistsOnlyAPublicIdAcrossRestarts() {
        val directory = folders.newFolder()
        val id = RelayIdentity.load(directory)
        assertTrue(id.matches(Regex("[a-zA-Z0-9_-]{22}")))
        assertEquals(id, RelayIdentity.load(directory))
        assertNotEquals(id, RelayIdentity.load(folders.newFolder()))
        assertEquals(16L, directory.listFiles()!!.single().length())
        if (BuildConfig.LAB_BROWSER_BASE.isEmpty()) {
            assertThrows(IllegalStateException::class.java) { RelayIdentity.address(id) }
        } else {
            assertEquals("https://127.0.0.1:19444/d/$id", RelayIdentity.address(id))
        }
    }

    @Test fun damagedIdentityDoesNotSilentlyReplaceTheAddress() {
        val directory = folders.newFolder()
        RelayIdentity.load(directory)
        directory.listFiles()!!.single().writeBytes(byteArrayOf(1))
        assertTrue(runCatching { RelayIdentity.load(directory) }.isFailure)
    }
}
