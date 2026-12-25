package dev.emocio

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.StatFs

data class DeviceReport(
    val virtual: Boolean, val release: String, val architecture: String?,
    val ram: Long?, val free: Long?, val lab: LinuxLabReport? = null
) {
    companion object {
        fun read(context: Context): DeviceReport {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
            val free = try {
                StatFs(context.filesDir.path).availableBytes
            } catch (_: IllegalArgumentException) {
                null
            }
            val virtual = DeviceCheck.isVirtual(Build.HARDWARE, Build.MODEL, Build.FINGERPRINT)
            val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            return DeviceReport(
                virtual, Build.VERSION.RELEASE, Build.SUPPORTED_ABIS.firstOrNull(),
                info.totalMem.takeIf { it > 0 }, free, LinuxLabReport.read(context.filesDir, debug, virtual)
            )
        }
    }
}
