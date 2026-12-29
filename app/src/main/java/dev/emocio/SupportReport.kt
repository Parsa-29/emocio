package dev.emocio

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast

internal object SupportReport {
    private enum class Issue(val advice: Int) {
        NONE(R.string.unknown),
        NO_SPACE(R.string.installer_space),
        ACCESS(R.string.support_access),
        DOWNLOAD(R.string.installer_download),
        CATALOG(R.string.installer_catalog),
        INTEGRITY(R.string.installer_integrity),
        STORAGE(R.string.installer_storage),
        MEMORY(R.string.check_low),
        PAYLOAD(R.string.setup_missing_files),
        SETUP(R.string.onboard_error),
        TIMEOUT(R.string.support_timeout),
        FOREGROUND(R.string.support_foreground),
        DISK(R.string.support_disk),
        UNKNOWN(R.string.support_unknown)
    }

    private fun issue(state: LocalState): Issue = when (state.phase) {
        LocalPhase.NO_SPACE -> Issue.NO_SPACE
        LocalPhase.FAILED -> when (state.detail) {
            "access" -> Issue.ACCESS
            "download" -> Issue.DOWNLOAD
            "catalog" -> Issue.CATALOG
            "integrity" -> Issue.INTEGRITY
            "storage" -> Issue.STORAGE
            "memory" -> Issue.MEMORY
            "payload" -> Issue.PAYLOAD
            "setup" -> Issue.SETUP
            "Timeout" -> Issue.TIMEOUT
            "Foreground start unavailable", "Foreground start denied" -> Issue.FOREGROUND
            "disks", "terminal-mount", "terminal-seed", "workspace" -> Issue.DISK
            else -> Issue.UNKNOWN
        }
        else -> Issue.NONE
    }

    fun failureMessage(state: LocalState): Int = issue(state).advice

    // Export only app constants, known categories and coarse readings. Never serialize either input.
    fun text(report: DeviceReport, state: LocalState, installed: Boolean): String {
        val target = report.target
        fun mib(bytes: Long?) = bytes?.takeIf { it >= 0 }?.div(1048576)?.toString() ?: "unknown"
        val pages = when (target.pageBytes) {
            4096L -> "4"
            16384L -> "16"
            else -> "other"
        }
        return listOf(
            "Emocio ${BuildConfig.VERSION_NAME}",
            "device=" + if (target.virtual) "emulator" else "phone",
            "api=${target.sdk}",
            "abi=" + if (target.abi == "arm64-v8a") "arm64" else "other",
            "pagesKiB=$pages",
            "availableRamMiB=" + mib(report.available),
            "freeStorageMiB=" + mib(report.free),
            "setup=" + if (installed) "installed" else SetupReadiness.check(report).name,
            "phase=${state.phase.name}",
            "issue=${issue(state).name}"
        ).joinToString("\n")
    }

    fun preview(activity: Activity, report: DeviceReport, state: LocalState, installed: Boolean): AlertDialog {
        val snapshot = text(report, state, installed)
        return AlertDialog.Builder(activity)
            .setTitle(R.string.support_preview)
            .setMessage(activity.getString(R.string.support_explanation) + "\n\n" + snapshot)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.support_share) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, snapshot)
                try {
                    activity.startActivity(Intent.createChooser(send, null))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(activity, R.string.support_unavailable, Toast.LENGTH_LONG).show()
                } catch (_: SecurityException) {
                    Toast.makeText(activity, R.string.support_unavailable, Toast.LENGTH_LONG).show()
                }
            }.show()
    }
}
