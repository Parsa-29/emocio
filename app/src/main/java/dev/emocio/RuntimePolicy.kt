package dev.emocio

internal enum class ServiceStatus { INACTIVE, STARTING, IDLE, WORKING, STOPPING }

internal val LocalState.serviceStatus: ServiceStatus get() = when (phase) {
    LocalPhase.IDLE, LocalPhase.FAILED, LocalPhase.NO_SPACE, LocalPhase.STOPPED -> ServiceStatus.INACTIVE
    LocalPhase.STOPPING -> ServiceStatus.STOPPING
    LocalPhase.READY -> when {
        terminal -> if (terminalBusy) ServiceStatus.WORKING else ServiceStatus.IDLE
        project.busy -> ServiceStatus.WORKING
        agent.status in activeCommands -> ServiceStatus.WORKING
        else -> ServiceStatus.IDLE
    }
    else -> ServiceStatus.STARTING
}

private val activeCommands = setOf(AgentPhase.CHECKING, AgentPhase.LOGIN, AgentPhase.CODE,
    AgentPhase.CANCELLING, AgentPhase.RUNNING, AgentPhase.LOGOUT)

internal val LocalState.serviceActive get() = serviceStatus != ServiceStatus.INACTIVE
internal val LocalState.needsCpu get() = serviceActive && serviceStatus != ServiceStatus.IDLE

/** Serialize the UI Stop request with the guest reader. Never signal the
 * serial port before the guest finishes configuring it. */
internal class ShutdownGate(private val sendStop: () -> Unit) {
    @Volatile var cancelled = false
        private set
    private var listening = false

    @Synchronized fun stop() {
        if (cancelled) return
        cancelled = true
        if (listening) sendStop()
    }

    @Synchronized fun ready() {
        if (listening) return
        listening = true
        if (cancelled) sendStop()
    }

    fun cleanExit(unmounted: Boolean) = cancelled && unmounted
}

/** One budget per explicit start, including all subsequent successful reboots. */
internal class TerminalRecovery {
    private var attempts = 0

    fun nextDelay(terminal: Boolean, ready: Boolean, blocked: Boolean, result: LocalPhase): Long? {
        if (!terminal || !ready || blocked || result != LocalPhase.FAILED) return null
        val delay = when (attempts) {
            0 -> 3_000L
            1 -> 10_000L
            else -> return null
        }
        attempts++
        return delay
    }
}

/** A legacy guest can continue under normal conditions. A requested reduction
 * must be acknowledged by the private serial channel within 15 seconds. */
internal class GuestBudget {
    private var requested = -1
    @Volatile var applied = -1
        private set
    private var deadline = Long.MAX_VALUE

    @Synchronized fun request(level: Int, now: Long): String? {
        if (level !in 0..2 || level == requested) return null
        requested = level
        applied = -1
        deadline = if (level == 0) Long.MAX_VALUE else now + 15_000
        return "POWER $level"
    }

    @Synchronized fun reply(line: String) {
        if (line == "EMOCIO_POWER $requested") {
            applied = requested
            deadline = Long.MAX_VALUE
        } else if (line == "EMOCIO_POWER unavailable" && requested > 0) deadline = 0
    }

    @Synchronized fun expired(now: Long) = now >= deadline
}
