package dev.emocio

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs

data class DeviceReport(
    val virtual: Boolean, val release: String, val architecture: String?,
    val ram: Long?, val free: Long?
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
            return DeviceReport(
                DeviceCheck.isVirtual(Build.HARDWARE, Build.MODEL, Build.FINGERPRINT),
                Build.VERSION.RELEASE, Build.SUPPORTED_ABIS.firstOrNull(),
                info.totalMem.takeIf { it > 0 }, free
            )
        }
    }
}
