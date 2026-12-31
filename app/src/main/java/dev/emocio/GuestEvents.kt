package dev.emocio

enum class LocalPhase {
    IDLE, INSTALLING, BOOTING, GIT, DOCKER, CODEX, READY, STOPPING, STOPPED, FAILED, NO_SPACE
}

data class LocalState(val phase: LocalPhase, val percent: Int = 0, val detail: String = "",
                    val agent: AgentState = AgentState(), val project: ProjectState = ProjectState(),
                    val terminal: Boolean = false, val terminalBusy: Boolean = false, val webEnabled: Boolean = false,
                    val browser: BrowserStatus = BrowserStatus.OFF, val remoteOrigin: String? = null,
                    val sealedAddress: String? = null, val alwaysOn: Boolean = false,
                    val waitingNetwork: Boolean = false, val retryUpdate: Boolean = false,
                    val estimate: DownloadRate.Estimate? = null, val dashboard: AgentDashboard? = null)

/** Only ordered markers from the live child process can advance the runtime card. */
class GuestEvents(private val terminal: Boolean = false, private val limits: GuestLimits? = null,
                  private val setup: Boolean = false) {
    init { require(!setup || terminal) }
    var setupStep = ""
        private set
    val setupFailed get() = setupStep == "failed"

    var sample: GuestSample? = null
        private set
    private var step = 0
    private val expected = if (terminal) listOf(
        Regex("AC LINUX aarch64 6\\.12\\.123-0-virt") to null,
        Regex("AC READY") to LocalPhase.READY
    ) else listOf(
        Regex("AC LINUX aarch64 6\\.12\\.123-0-virt") to LocalPhase.GIT,
        Regex("AC GIT [0-9a-f]{40}") to LocalPhase.DOCKER,
        Regex("AC DOCKER 28\\.3\\.3") to LocalPhase.CODEX,
        Regex("AC CODEX codex-cli 0\\.180\\.0") to null,
        Regex("AC READY") to LocalPhase.READY
    )

    fun accept(line: String): LocalPhase? {
        if (!line.startsWith("AC ")) return null
        if (terminal && limits != null && step == 1) {
            if (line.startsWith("AC METRICS ")) {
                check(sample == null)
                sample = GuestSample.parse(line, limits)
                return null
            }
            check(sample != null)
        }
        if (setup && step == 1) {
            if (line == "AC READY") {
                check(setupStep == "ok" || setupFailed)
            } else {
                setupStep = when (line) {
                    "AC SETUP CODEX" -> "codex".also { check(setupStep.isEmpty()) }
                    "AC SETUP CLAUDE" -> "claude".also { check(setupStep == "codex") }
                    "AC SETUP OK" -> "ok".also { check(setupStep == "claude") }
                    "AC SETUP FAILED" -> "failed".also { check(setupStep in setOf("codex", "claude")) }
                    else -> error("Invalid setup event")
                }
                return if (setupFailed || setupStep == "ok") null else LocalPhase.BOOTING
            }
        }
        // A rejected setup still sends its initial metadata before acknowledging shutdown.
        if (step == expected.size && setupFailed && AgentDashboard.parse(line) != null) return null
        if (step == expected.size && line == "AC ALIVE") return null
        check(step < expected.size && expected[step].first.matches(line)) { "Invalid boot event" }
        return expected[step++].second
    }
}
