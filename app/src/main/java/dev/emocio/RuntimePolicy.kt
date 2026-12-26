package dev.emocio

internal enum class ServiceStatus { INACTIVE, STARTING, IDLE, WORKING, STOPPING }

internal val LocalState.serviceStatus: ServiceStatus get() = when (phase) {
    LocalPhase.IDLE, LocalPhase.FAILED, LocalPhase.NO_SPACE, LocalPhase.STOPPED -> ServiceStatus.INACTIVE
    LocalPhase.STOPPING -> ServiceStatus.STOPPING
    LocalPhase.READY -> when {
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
