package dev.emocio

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class AgentStateTest {
    private val fixture = "total > 10000"
    private val hash = "a".repeat(40)
    private fun work(data: String, id: String = hash) =
        "AC WORK $id " + Base64.getEncoder().encodeToString(data.toByteArray())
    private val initial = AgentState().receive(work(fixture), fixture).receive("AC ONLINE", fixture)

    @Test fun taskRequiresUserLoginAndARealChange() {
        assertFalse(initial.allows("RUN"))
        val login = initial.request("LOGIN").receive("AC CODE ABCD-1234", fixture)
        assertEquals("ABCD-1234", login.code)
        assertFalse(login.toString().contains("ABCD-1234"))
        assertTrue(login.allows("CANCEL"))
        val ready = login.receive("AC SIGNED_IN", fixture)
        assertNull(ready.code)
        assertTrue(ready.allows("RUN"))
        val job = ready.request("RUN")
        assertFalse(job.allows("RUN"))
        val fixed = job.receive(work("total >= 10000", "b".repeat(40)), fixture)
        assertTrue(fixed.fixed)
        assertEquals(AgentPhase.SAVED, fixed.status)
        assertFalse(fixed.allows("RUN"))
        assertTrue(fixed.request("LOGOUT").receive("AC SIGNED_OUT", fixture).allows("LOGIN"))
    }

    @Test fun rejectsUnsolicitedOrInvalidRepliesWithoutLeakingInput() {
        for (line in listOf("AC SIGNED_IN", "AC CODE PRIVATE", work("total >= 10000"),
            "AC LOGIN_ERROR", "AC CODE abc?secret")) {
            val error = assertThrows(IllegalStateException::class.java) { initial.receive(line, fixture) }
            assertFalse(error.message.orEmpty().contains(line))
        }
        assertThrows(IllegalStateException::class.java) {
            AgentState().receive(work("evil"), fixture)
        }
    }

    @Test fun offlineRetryAndCancelledLogin() {
        val down = AgentState().receive(work(fixture), fixture).receive("AC OFFLINE", fixture)
        assertFalse(down.allows("LOGIN"))
        val retry = down.request("PROBE").receive("AC ONLINE", fixture)
        val cancelled = retry.request("LOGIN").receive("AC CODE ABCD-1234", fixture)
            .request("CANCEL").receive("AC SIGNED_OUT", fixture)
        assertTrue(cancelled.allows("LOGIN"))
        assertNull(cancelled.code)
    }

    @Test fun cancellationRacingWithApprovalForcesLogout() {
        val login = initial.request("LOGIN").receive("AC CODE ABCD-1234", fixture)
        val race = login.request("CANCEL").receive("AC SIGNED_IN", fixture)
        assertEquals(AgentPhase.LOGOUT, race.status)
        assertFalse(race.allows("RUN"))
    }

    @Test fun uncertainTurnCannotBeSubmittedAgain() {
        val running = initial.request("LOGIN").receive("AC CODE ABCD-1234", fixture)
            .receive("AC SIGNED_IN", fixture).request("RUN")
        for (line in listOf("AC TASK_ERROR", "AC RESULT_ERROR")) {
            val state = running.receive(line, fixture)
            assertFalse(state.allows("RUN"))
            assertTrue(state.allows("LOGOUT"))
        }
    }
}
