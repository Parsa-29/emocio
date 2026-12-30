package dev.emocio

import java.io.File

/** Never initiate enrollment or agent setup from an unattended boot. */
internal fun managedRuntimeReady(directory: File, selfService: Boolean): Boolean {
    val root = directory.resolve("runtime")
    return RelayEnrollment.registered(directory) && root.resolve("active").isFile &&
        root.resolve("terminal.ext4").isFile && (!selfService || root.resolve("agents-ready-v1").isFile)
}

/** One instance per running VM. All transitions are confined to the main thread. */
internal class AlwaysOnPolicy {
    private var cancelled = false
    private var active = false
    private var online = false
    private var delay = 1000L

    fun network(connected: Boolean) {
        online = connected
        if (!connected) active = false
    }

    fun begin(): Boolean {
        if (cancelled || !online || active) return false
        active = true
        return true
    }

    fun ready() { delay = 1000L }

    fun ended(status: BrowserStatus): Long? {
        if (status == BrowserStatus.OFF) cancel()
        if (!active || !online || cancelled) return null
        active = false
        return delay.also { delay = minOf(delay * 2, 30000L) }
    }

    fun cancel() {
        cancelled = true
        active = false
    }
}
