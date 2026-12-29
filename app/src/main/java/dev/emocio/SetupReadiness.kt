package dev.emocio

import android.content.Context
import java.io.File

/** Preflight for the first terminal installation. The installer still verifies actual disk use. */
internal enum class SetupReadiness(private val advice: Int) {
    BUILD(R.string.setup_wrong_build),
    SDK(R.string.check_sdk),
    ABI(R.string.check_abi),
    PAGES(R.string.check_pages),
    FILES(R.string.setup_missing_files),
    UNKNOWN(R.string.setup_unknown),
    MEMORY(R.string.check_low),
    SPACE(R.string.setup_space),
    RESUME(R.string.setup_resume),
    READY(R.string.setup_ready);

    val ready get() = this == READY || this == RESUME

    fun message(context: Context, report: DeviceReport): String {
        if (this != SPACE && this != READY) return context.getString(advice)
        val locale = context.resources.configuration.locales[0]
        val needed = report.terminalStorage?.needed ?: return context.getString(R.string.setup_unknown)
        val free = report.free ?: return context.getString(R.string.setup_unknown)
        return context.getString(advice, DeviceCheck.displayBytes(needed, locale), DeviceCheck.displayBytes(free, locale))
    }

    companion object {
        // RuntimeInstaller keeps verified images in guest-N and compressed prefixes in downloads.
        // Neither is counted by the bundled manifest used for the first-install estimate.
        fun hasStagedInstall(root: File): Boolean =
            root.resolve("terminal.ext4").isFile ||
                root.resolve("downloads").listFiles().orEmpty().any {
                    it.name.endsWith(".part") && it.isFile && it.length() > 0
                } || root.listFiles().orEmpty().any { dir ->
                    dir.name.matches(Regex("guest-[0-9]+")) && dir.listFiles().orEmpty().any { it.isFile && it.length() > 0 }
                }

        fun check(report: DeviceReport): SetupReadiness {
            when (report.target.blocker()) {
                RuntimeBlock.BUILD -> return BUILD
                RuntimeBlock.SDK -> return SDK
                RuntimeBlock.ABI -> return ABI
                RuntimeBlock.PAGES -> return PAGES
                RuntimeBlock.FILES -> return FILES
                null -> Unit
            }
            val available = report.available ?: return UNKNOWN
            if (GuestLimits.choose(available, report.cores, low = report.limits == null) == null) return MEMORY
            if (report.stagedInstall) return RESUME
            val needed = report.terminalStorage?.needed ?: return UNKNOWN
            val free = report.free ?: return UNKNOWN
            return if (free < needed) SPACE else READY
        }
    }
}
