package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class ProjectStateTest {
    private val selected = ProjectState(name = "org/repo", head = "a".repeat(40))

    @Test fun visibleReviewPreservesLineEndingChanges() {
        assertEquals("-old␍\n+new\n", selected.copy(diff = "-old\r\n+new\n").visibleDiff)
    }

    @Test fun guestOwnershipAndReview() {
        assertFalse(ProjectState().allows("run", true))
        assertFalse(selected.allows("run", false))
        assertTrue(selected.allows("run", true))
        val running = selected.start("run")
        assertFalse(running.allows("run", true))
        assertTrue(running.canCancel)
        assertFalse(running.allows("open", true))
        val review = selected.copy(changes = 1, diff = "diff")
        for (op in listOf("run", "list", "forget", "close")) assertFalse(review.allows(op, true))
        assertTrue(review.allows("apply", false))
        assertTrue(review.allows("discard", true))
        assertFalse(review.start("apply").canCancel)
    }

    @Test fun liveProgressBoundedAndNoSensitiveDiagnostics() {
        val running = selected.start("run").append("read", "private.txt")
            .append("delta", "part ").append("delta", "two")
        assertEquals("part two", running.output)
        assertTrue(running.activity.contains("private.txt"))
        assertFalse(running.toString().contains("private"))
        assertTrue(running.append("delta", "x".repeat(50000)).output.length <= 24000)
        assertEquals("complete", running.append("answer", "complete").output)
    }
}
