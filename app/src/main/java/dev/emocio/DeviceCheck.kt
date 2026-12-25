package dev.emocio

enum class AgentStatus { UNTESTED }

object DeviceCheck {
    // Resource checks are never proof that an agent can run.
    val agentStatus = AgentStatus.UNTESTED

    fun isVirtual(hardware: String, model: String, fingerprint: String): Boolean =
        hardware in setOf("ranchu", "goldfish") || model.startsWith("sdk_gphone") ||
            fingerprint.contains("/sdk_gphone") || model.contains("Android SDK built for")

    fun displayBytes(bytes: Long, locale: java.util.Locale): String =
        when {
            bytes < 1024L -> "$bytes B"
            bytes < 1_048_576L -> String.format(locale, "%.1f KiB", bytes / 1024.0)
            bytes < 1_073_741_824L -> String.format(locale, "%.1f MiB", bytes / 1_048_576.0)
            else -> String.format(locale, "%.1f GiB", bytes / 1_073_741_824.0)
        }

    fun canRunSample(bytes: Long?): Boolean = bytes != null && bytes >= 1024L * 1024
}
