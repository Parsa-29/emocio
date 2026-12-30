package dev.emocio

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectIsolationTest {
    private val sent = mutableListOf<Int>()
    private val sink = TerminalSink { kind, _ -> sent.add(kind) }
    private val browser = object : WebEndpoint {
        override fun output(bytes: ByteArray) = Unit
        override fun close() = Unit
    }

    @After fun reset() = TerminalIO.bind(null)

    @Test fun browserWaitsForTheCurrentGuestsVariableAcknowledgement() {
        TerminalIO.bind(sink)
        TerminalIO.receive(sink, byteArrayOf(1), 10)
        var accepted: Boolean? = null
        assertTrue(TerminalIO.variables("demo\nKEY=value".toByteArray()) { accepted = it })
        assertFalse(TerminalIO.enableWeb(browser))
        TerminalIO.receive(TerminalSink { _, _ -> }, byteArrayOf(1), 9)
        assertNull(accepted)
        assertFalse(TerminalIO.enableWeb(browser))
        TerminalIO.receive(sink, byteArrayOf(1), 9)
        assertEquals(true, accepted)
        assertTrue(TerminalIO.enableWeb(browser))
        assertFalse(TerminalIO.variables("demo\n".toByteArray()) { fail() })
        assertEquals(listOf(9), sent)
    }

    @Test fun browserCannotSubmitPrivateFramesToTheGuest() {
        TerminalIO.bind(sink)
        TerminalIO.receive(sink, byteArrayOf(1), 10)
        assertTrue(TerminalIO.enableWeb(browser))
        for (kind in listOf(9, 4, 10, 3, 0, 257)) {
            assertFalse(TerminalIO.fromWeb(browser, kind, "demo\n".toByteArray()))
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun projectValuesUseTheGuestsPrintableUnicodeRules() {
        assertTrue(ProjectVariables.valid("demo", "LABEL=ქართული text 🍋"))
        for (bad in listOf('\u200B', '\u2028', '\u2029', '\u00A0', '\uD800', '\uE000')) {
            assertFalse(ProjectVariables.valid("demo", "LABEL=a" + bad + "b"))
        }
    }
}
