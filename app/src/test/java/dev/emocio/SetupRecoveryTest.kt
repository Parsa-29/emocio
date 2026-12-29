package dev.emocio

import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SetupRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    @Test fun onlySetupIntentSurvivesProcessDeathAndExplicitStopClearsIt() {
        val folder = tmp.root
        SetupJournal(folder).begin(false)
        assertEquals(RestartSetup.INSTALL, SetupJournal(folder).pending())
        SetupJournal(folder).begin(true)
        assertEquals(RestartSetup.UPDATE, SetupJournal(folder).pending())
        assertEquals("UPDATE", folder.listFiles()!!.single().readText())
        SetupJournal(folder).clear()
        assertNull(SetupJournal(folder).pending())
    }
    @Test fun malformedCheckpointNeverStartsAnything() {
        SetupJournal(tmp.root).begin(true)
        tmp.root.listFiles()!!.single().writeText("bad")
        assertNull(SetupJournal(tmp.root).pending())
    }
    @Test fun onlyTransientTransferErrorsRetryAndStopInterruptsBackoff() {
        var calls = 0
        val waits = mutableListOf<Long>()
        val result = retryTransfer({ waits.add(it) }) {
            if (++calls == 1) throw EOFException()
            if (calls == 2) throw SocketTimeoutException()
            42
        }
        assertEquals(42, result)
        assertEquals(listOf(1000L, 3000L), waits)
        calls = 0
        assertThrows(EOFException::class.java) {
            retryTransfer({}) { calls++; throw EOFException() }
        }
        assertEquals(3, calls)
        for (e in listOf(InstallError("access"), InstallError("integrity"), NoRuntimeSpace(), IOException())) {
            assertThrows(IOException::class.java) { retryTransfer({ error("unsafe retry") }) { throw e } }
        }
        assertThrows(InterruptedException::class.java) {
            retryTransfer({ throw InterruptedException() }) { throw EOFException() }
        }
    }
}
