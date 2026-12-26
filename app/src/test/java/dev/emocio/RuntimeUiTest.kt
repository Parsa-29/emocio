package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class RuntimeUiTest {
    private val queued = mutableListOf<Runnable>()
    private val rendered = mutableListOf<ProjectState>()
    private val preview = ProjectPreview(
        schedule = { queued.add(it) },
        remove = { queued.remove(it) },
        render = { rendered.add(it) }
    )
    private val running = ProjectState(name = "example/project").start("run")

    @Test fun burstQueuesOnePreviewWithoutLosingOutput() {
        var latest = running
        repeat(100) {
            latest = latest.append("delta", "ა")
            assertTrue(preview.defer(running, latest))
        }
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertEquals("ა".repeat(100), rendered.single().output)
        assertTrue(preview.defer(latest, latest.append("read", "README")))
        queued.removeAt(0).run()
        assertEquals(2, rendered.size)
        assertTrue(rendered.last().activity.contains("README"))
    }

    @Test fun projectTransitionsBypassPreviewAndDropStaleCallbacks() {
        assertFalse(preview.defer(null, running))
        for (next in listOf(running.copy(cancelling = true), running.copy(op = "", result = "done"),
                running.copy(id = running.id + 1), running.copy(op = "open"))) {
            assertTrue(preview.defer(running, running.append("delta", "temporary")))
            assertFalse(preview.defer(running, next))
            assertTrue(queued.isEmpty())
        }
        assertTrue(rendered.isEmpty())
    }

    @Test fun detachingDropsPendingPreviewAndReattachingCanResume() {
        val next = running.append("delta", "hi")
        preview.defer(running, next)
        preview.cancel()
        assertTrue(queued.isEmpty())
        assertTrue(preview.defer(running, next))
        queued.single().run()
        assertEquals(next, rendered.single())
    }

    @Test fun refreshesStorageOnRuntimeTransitionsOnly() {
        assertTrue(LocalPhase.BOOTING.refreshStorageAfter(LocalPhase.INSTALLING))
        assertTrue(LocalPhase.READY.refreshStorageAfter(LocalPhase.CODEX))
        assertTrue(LocalPhase.STOPPED.refreshStorageAfter(LocalPhase.STOPPING))
        assertTrue(LocalPhase.FAILED.refreshStorageAfter(LocalPhase.READY))
        assertTrue(LocalPhase.NO_SPACE.refreshStorageAfter(LocalPhase.INSTALLING))
        assertFalse(LocalPhase.INSTALLING.refreshStorageAfter(LocalPhase.IDLE))
        for (phase in LocalPhase.entries) assertFalse(phase.refreshStorageAfter(phase))
    }
}
