package dev.emocio

/** Derive the next step from live facts. No saved completion flag can outlive a disk or account. */
internal enum class FirstRun(val index: Int, val advice: Int) {
    CHECK(1, R.string.path_check),
    INVITE(1, R.string.path_invite),
    INSTALL(2, R.string.path_install),
    DETECT(3, R.string.path_detect),
    REPAIR(3, R.string.path_repair),
    CONNECT(3, R.string.path_connect),
    WORK(4, R.string.path_work);

    companion object {
        fun next(state: LocalState, installed: Boolean, enrolled: Boolean, readiness: SetupReadiness?): FirstRun? {
            if (state.webEnabled || state.alwaysOn) return null
            return when (state.phase) {
                LocalPhase.IDLE, LocalPhase.STOPPED -> when {
                    installed -> null
                    readiness?.ready != true -> CHECK
                    enrolled -> INSTALL
                    else -> INVITE
                }
                LocalPhase.INSTALLING, LocalPhase.BOOTING -> if (!installed && state.terminal) INSTALL else null
                LocalPhase.READY -> {
                    if (!state.terminal || ControlCenter.occupied(state.dashboard)) return null
                    val hints = listOfNotNull(state.dashboard?.codex, state.dashboard?.claude)
                    when {
                        hints.any { it.installed && it.credentials } -> WORK
                        hints.any { it.installed } -> CONNECT
                        hints.size == 2 -> REPAIR
                        else -> DETECT
                    }
                }
                else -> null
            }
        }
    }
}
