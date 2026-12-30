package dev.emocio

internal enum class Repair { NOTIFICATIONS, SPACE, COOL, RETRY, REVIEW, NETWORK, CLEAR, MEMORY }

internal object ControlCenter {
    fun occupied(dashboard: AgentDashboard?) = dashboard?.claude?.remote == RemoteHint.ACTIVE ||
        dashboard?.codex?.remote == RemoteHint.ACTIVE

    fun command(state: LocalState, agent: String, action: StudioAction): String? {
        if (state.phase != LocalPhase.READY || !state.terminal || state.webEnabled || state.alwaysOn || occupied(state.dashboard)) return null
        val hint = when (agent) {
            "claude" -> state.dashboard?.claude
            "codex" -> state.dashboard?.codex
            else -> null
        } ?: return null
        if (action == StudioAction.SETUP)
            return action.command().takeIf { agent == "claude" && !hint.installed }
        if (!hint.installed) return null
        return when (action) {
            StudioAction.UPGRADE_CLAUDE -> action.command().takeIf { agent == "claude" && hint.remote == RemoteHint.IDLE }
            StudioAction.TOOLS -> action.command()
            StudioAction.STATUS, StudioAction.LOGIN, StudioAction.LOGOUT -> action.command(agent)
            StudioAction.RUN, StudioAction.REMOTE -> action.command(agent).takeIf { hint.credentials && hint.remote == RemoteHint.IDLE }
            StudioAction.PAIR -> action.command(agent).takeIf { hint.credentials && hint.remote == RemoteHint.IDLE }
            StudioAction.UNPAIR -> action.command(agent).takeIf { hint.remote == RemoteHint.REQUESTED }
            else -> null
        }
    }

    fun canUpdateLinux(state: LocalState, installed: Boolean, installer: Boolean) =
        installed && installer && !state.serviceActive && !state.webEnabled && !state.alwaysOn

    fun repair(report: DeviceReport, state: LocalState, installed: Boolean): Repair {
        val setup = if (!installed && !state.serviceActive) SetupReadiness.check(report) else null
        return when {
            report.target.blocker() != null -> Repair.REVIEW
            state.phase == LocalPhase.NO_SPACE || setup == SetupReadiness.SPACE ||
                (report.free ?: Long.MAX_VALUE) < RuntimeResources.reserveBytes -> Repair.SPACE
            (report.thermal ?: 0) >= 3 || (report.batteryTenths ?: 0) >= 430 -> Repair.COOL
            !state.serviceActive && (report.limits == null || setup == SetupReadiness.MEMORY) -> Repair.MEMORY
            state.waitingNetwork -> Repair.NETWORK
            state.phase == LocalPhase.FAILED -> if (state.terminal && !state.alwaysOn && !state.webEnabled &&
                state.detail in setOf("download", "setup", "Timeout")) Repair.RETRY else Repair.REVIEW
            setup == SetupReadiness.UNKNOWN || report.free == null -> Repair.REVIEW
            !report.notifications -> Repair.NOTIFICATIONS
            else -> Repair.CLEAR
        }
    }
}
