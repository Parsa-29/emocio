package dev.emocio

import java.util.Base64

enum class AgentPhase {
    CHECKING, OFFLINE, ONLINE, LOGIN, CODE, CANCELLING, LOGIN_ERROR, SIGNED_IN, RUNNING,
    TASK_ERROR, RESULT_ERROR, SAVED, LOGOUT
}

/** Only messages derived from a running guest are accepted. Never echo inputs in diagnostics. */
data class AgentState(
    val status: AgentPhase = AgentPhase.CHECKING,
    val commit: String = "",
    val fixed: Boolean = false,
    val code: String? = null
) {
    override fun toString() = "AgentState($status)"

    fun allows(command: String): Boolean = when (command) {
        "PROBE" -> status == AgentPhase.OFFLINE || status == AgentPhase.LOGIN_ERROR
        "LOGIN" -> status == AgentPhase.ONLINE || status == AgentPhase.LOGIN_ERROR
        "CANCEL" -> status == AgentPhase.CODE
        "RUN" -> !fixed && status == AgentPhase.SIGNED_IN
        "LOGOUT" -> status in setOf(AgentPhase.SIGNED_IN, AgentPhase.SAVED, AgentPhase.TASK_ERROR, AgentPhase.RESULT_ERROR)
        else -> false
    }

    fun request(command: String): AgentState {
        check(allows(command))
        val phase = when (command) {
            "PROBE" -> AgentPhase.CHECKING
            "LOGIN" -> AgentPhase.LOGIN
            "CANCEL" -> AgentPhase.CANCELLING
            "RUN" -> AgentPhase.RUNNING
            "LOGOUT" -> AgentPhase.LOGOUT
            else -> error("unknown command")
        }
        return copy(status = phase, code = null)
    }

    fun receive(line: String, fixture: String): AgentState {
        if (line.startsWith("AC WORK ")) {
            val fields = line.split(' ')
            check(fields.size == 4 && fields[2].matches(Regex("[a-f0-9]{40}")))
            val correction = fixture.replace("total > 10000", "total >= 10000")
            fun encoded(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())
            val solved = fields[3] == encoded(correction)
            check(fixture != correction && (solved || fields[3] == encoded(fixture)))
            check((commit.isEmpty() && status == AgentPhase.CHECKING) ||
                (status == AgentPhase.RUNNING && solved && fields[2] != commit))
            return copy(commit = fields[2], fixed = solved,
                status = if (status == AgentPhase.RUNNING) AgentPhase.SAVED else status)
        }
        check(commit.isNotEmpty())
        val phase = when (status) {
            AgentPhase.CHECKING -> when (line) {
                "AC ONLINE" -> AgentPhase.ONLINE
                "AC OFFLINE" -> AgentPhase.OFFLINE
                else -> null
            }
            AgentPhase.LOGIN, AgentPhase.CODE, AgentPhase.CANCELLING -> when {
                line == "AC LOGIN_ERROR" -> AgentPhase.LOGIN_ERROR
                line == "AC SIGNED_OUT" -> AgentPhase.ONLINE
                line == "AC SIGNED_IN" && status == AgentPhase.CANCELLING -> AgentPhase.LOGOUT
                line == "AC SIGNED_IN" && status == AgentPhase.CODE -> AgentPhase.SIGNED_IN
                status == AgentPhase.LOGIN && line.matches(Regex("AC CODE [A-Z0-9-]{6,16}")) ->
                    return copy(status = AgentPhase.CODE, code = line.removePrefix("AC CODE "))
                else -> null
            }
            AgentPhase.LOGOUT -> if (line == "AC SIGNED_OUT") AgentPhase.ONLINE else null
            AgentPhase.RUNNING -> when (line) {
                "AC TASK_ERROR" -> AgentPhase.TASK_ERROR
                "AC RESULT_ERROR" -> AgentPhase.RESULT_ERROR
                else -> null
            }
            else -> null
        }
        return copy(status = checkNotNull(phase), code = null)
    }
}
