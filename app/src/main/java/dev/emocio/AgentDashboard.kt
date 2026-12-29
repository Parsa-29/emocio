package dev.emocio

enum class RemoteHint { IDLE, ACTIVE, REQUESTED }
data class AgentHint(val installed: Boolean, val credentials: Boolean, val remote: RemoteHint)
data class AgentDashboard(val codex: AgentHint?, val claude: AgentHint?) {
    companion object {
        private val wire = Regex("AC AGENTS ([01][01][012]|---) ([01][01][01]|---)")

        fun parse(line: String): AgentDashboard? {
            val groups = wire.matchEntire(line)?.groupValues ?: return null
            fun decode(value: String) = if (value == "---") null else AgentHint(
                value[0] == '1', value[1] == '1', RemoteHint.entries[value[2] - '0'])
            return AgentDashboard(decode(groups[1]), decode(groups[2]))
        }
    }
}
