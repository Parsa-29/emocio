package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class OnboardingTest {
    private fun boot() = GuestEvents(terminal = true, setup = true).apply {
        accept("AC LINUX aarch64 6.12.123-0-virt")
    }

    @Test fun requiresBothChecksInOrderBeforeReady() {
        val guest = boot()
        assertThrows(IllegalStateException::class.java) { guest.accept("AC READY") }
        assertThrows(IllegalStateException::class.java) { guest.accept("AC SETUP CLAUDE") }
        assertEquals(LocalPhase.BOOTING, guest.accept("AC SETUP CODEX"))
        assertEquals("codex", guest.setupStep)
        assertThrows(IllegalStateException::class.java) { guest.accept("AC SETUP OK") }
        assertEquals(LocalPhase.BOOTING, guest.accept("AC SETUP CLAUDE"))
        assertEquals("claude", guest.setupStep)
        assertNull(guest.accept("AC SETUP OK"))
        assertEquals(LocalPhase.READY, guest.accept("AC READY"))
        assertNull(guest.accept("AC ALIVE"))
        assertThrows(IllegalStateException::class.java) { guest.accept("AC SETUP OK") }
    }

    @Test fun failedSetupOnlyAllowsOrderlyShutdown() {
        for (second in listOf(false, true)) {
            val guest = boot()
            guest.accept("AC SETUP CODEX")
            if (second) guest.accept("AC SETUP CLAUDE")
            guest.accept("AC SETUP FAILED")
            assertTrue(guest.setupFailed)
            assertThrows(IllegalStateException::class.java) { guest.accept("AC SETUP OK") }
            assertEquals(LocalPhase.READY, guest.accept("AC READY"))
            assertNull(guest.accept("AC AGENTS 100 000"))
            assertTrue(guest.setupFailed)
        }
        val normal = GuestEvents(terminal = true)
        normal.accept("AC LINUX aarch64 6.12.123-0-virt")
        assertThrows(IllegalStateException::class.java) { normal.accept("AC SETUP CODEX") }
    }
}
