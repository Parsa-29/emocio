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

    // Display whole available MiB near the setup threshold. 1535 MiB is still insufficient.
    fun availableRam(bytes: Long, locale: java.util.Locale): String =
        if (bytes < 2048L * 1048576L) "${bytes / 1048576L} MiB" else displayBytes(bytes, locale)

    fun canRunSample(bytes: Long?): Boolean = bytes != null && bytes >= 1024L * 1024
}

enum class RuntimeBlock { BUILD, SDK, ABI, PAGES, FILES }

data class RuntimeTarget(val debug: Boolean, val pilot: Boolean, val virtual: Boolean,
                         val sdk: Int, val abi: String?, val pageBytes: Long, val payload: Boolean,
                         val production: Boolean = false, val selfService: Boolean = false) {
    // Production onboarding can be exercised on an API 36 AVD with the same phone limits.
    private val betaAvd get() = production && !debug && pilot && selfService && virtual

    fun blocker(): RuntimeBlock? = when {
        (!debug && !production) || (pilot == virtual && !betaAvd) -> RuntimeBlock.BUILD
        if (virtual) sdk != 36 else sdk !in 34..36 -> RuntimeBlock.SDK
        abi != "arm64-v8a" -> RuntimeBlock.ABI
        pageBytes != 4096L && pageBytes != 16384L -> RuntimeBlock.PAGES
        !payload -> RuntimeBlock.FILES
        else -> null
    }
}

data class GuestLimits(val ramMiB: Int, val cores: Int) {
    companion object {
        // Keep at least 512 MiB available outside the VM and cap the translation workload.
        fun choose(availableBytes: Long, cores: Int, low: Boolean): GuestLimits? {
            val free = availableBytes / 1048576
            if (low || free < 1536 || cores < 1) return null
            return GuestLimits(if (free >= 2048) 1536 else 1024, if (cores >= 3) 2 else 1)
        }
    }
}

data class GuestSample(val memoryKiB: Int, val cores: Int, val gitMs: Int, val computeMs: Int, val ptyMs: Int) {
    companion object {
        fun parse(line: String, limits: GuestLimits): GuestSample {
            check(line.matches(Regex("AC METRICS [0-9]{1,7} [12]( [0-9]{1,6}){3}")))
            val values = line.split(' ').drop(2).map(String::toInt)
            val expected = limits.ramMiB * 1024
            // Linux subtracts reserved kernel memory from MemTotal.
            check(values[0] in (expected * 3 / 4)..expected && values[1] == limits.cores)
            return GuestSample(values[0], values[1], values[2], values[3], values[4])
        }
    }
}
