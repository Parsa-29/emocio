package dev.emocio

import java.io.DataInputStream
import org.junit.Assert.*
import org.junit.Test

class WorkspaceChannelTest {
    @Test fun workspaceFramesAreSeparateFromTerminalInput() {
        for (kind in 8..10) {
            val data = TerminalFrame.encode(kind, byteArrayOf(1))
            assertEquals(kind, TerminalFrame.guest(DataInputStream(data.inputStream())).first)
            assertTrue(runCatching { TerminalFrame.readClient(DataInputStream(data.inputStream())) }.isFailure)
        }
    }
    @Test fun dotenvRejectsUnsafeAndDuplicateKeys() {
        assertTrue(ProjectVariables.valid("demo","APP_KEY=synthetic=value\nSERVICE=ok"))
        assertFalse(ProjectVariables.valid("../demo","APP=ok"))
        for (bad in listOf("LD_PRELOAD=x","PATH=x","GIT_DIR=x","API_KEY=x\nAPI_KEY=y","A=\u0000","BAD"))
            assertFalse(ProjectVariables.valid("demo",bad))
    }
}
