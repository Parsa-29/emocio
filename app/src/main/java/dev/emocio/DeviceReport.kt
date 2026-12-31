package dev.emocio

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import java.io.File

data class DeviceReport(
    val virtual: Boolean, val release: String, val architecture: String?,
    val ram: Long?, val free: Long?, val lab: LinuxLabReport?,
    val target: RuntimeTarget, val available: Long?, val cores: Int, val limits: GuestLimits?,
    val charging: Boolean?, val batteryTenths: Int?, val thermal: Int?, val notifications: Boolean,
    val terminalStorage: StoragePlan?, val projectStorage: StoragePlan?,
    val storageTotal: Long? = null, val stagedInstall: Boolean = false
) {
    companion object {
        private fun memory(context: Context) = ActivityManager.MemoryInfo().also {
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)
        }

        fun limits(context: Context): GuestLimits? {
            val info = memory(context)
            val power = reading(context, null, info.availMem)
            return profile(context, info, Runtime.getRuntime().availableProcessors(), power, StatFs(context.filesDir.path).availableBytes)
        }

        private fun profile(context: Context, info: ActivityManager.MemoryInfo, cores: Int, power: Reading, free: Long?): GuestLimits? {
            val base = if (BuildConfig.PHONE_PILOT)
                GuestLimits.choose(info.availMem, cores, info.lowMemory) ?: return null
            else GuestLimits(1536, 2)
            return ThermalGuard.mode(context).limit(RuntimeResources.profile(base, power, free), ThermalGuard.level)
        }

        fun target(context: Context): RuntimeTarget {
            val app = context.applicationInfo
            val native = File(app.nativeLibraryDir)
            return RuntimeTarget(app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0, BuildConfig.PHONE_PILOT,
                DeviceCheck.isVirtual(Build.HARDWARE, Build.MODEL, Build.FINGERPRINT), Build.VERSION.SDK_INT,
                Build.SUPPORTED_ABIS.firstOrNull(), Os.sysconf(OsConstants._SC_PAGESIZE),
                listOf("liblaunch.so", "libloader.so", "libqemu.so", "libandroidhost.so").all {
                    File(native, it).isFile
                }, BuildConfig.PRODUCTION_RUNTIME,
                selfService = BuildConfig.SELF_SERVICE && BuildConfig.DEVICE_ENROLLMENT &&
                    BuildConfig.PRODUCTION_RELAY && !BuildConfig.INSTALLER_LAB)
        }

        // Called on the worker before offering Linux. Check the complete packaged file list.
        fun payloadPresent(context: Context): Boolean = runCatching {
            val native = File(context.applicationInfo.nativeLibraryDir)
            val names = context.assets.list("runtime").orEmpty().toSet()
            names.containsAll(listOf("manifest.txt", "terminal.txt", "libraries.txt")) &&
                (if (BuildConfig.RUNTIME_BASE.isNotEmpty()) BuildConfig.RUNTIME_KEY.isNotEmpty()
                 else names.containsAll(listOf("Image.acimg", "initrd.acimg", "linux.ext4.acimg",
                     "terminal.ext4.acimg", "workspace.ext4.acimg"))) &&
                context.assets.open("runtime/libraries.txt").bufferedReader().useLines { lines ->
                    lines.all { File(native, it.substringAfter(' ')).isFile }
                }
        }.getOrDefault(false)

        internal fun reading(context: Context, guest: GuestLoad?, available: Long = memory(context).availMem): Reading {
            val battery = runCatching {
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull()
            val charging = when (battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
                BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
                else -> null
            }
            val temperature = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                ?.takeIf { it in -1000..1500 }
            val thermal = if (Build.VERSION.SDK_INT >= 29) runCatching {
                context.getSystemService(PowerManager::class.java)?.currentThermalStatus
            }.getOrNull() else null
            val level = battery?.let { batteryPercent(it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)) }
            return Reading(System.currentTimeMillis(), temperature, level, charging, thermal,
                (available / 1048576).toInt().takeIf { available > 0 }, guest?.cpu, guest?.agents)
        }

        fun read(context: Context): DeviceReport {
            val info = memory(context)
            val storage = runCatching { StatFs(context.filesDir.path) }.getOrNull()
            val free = storage?.availableBytes
            val device = target(context)
            val target = device.copy(payload = device.payload && payloadPresent(context))
            val cores = Runtime.getRuntime().availableProcessors()
            val power = reading(context, null, info.availMem)
            val root = File(context.noBackupFilesDir, "runtime")
            val files = RuntimeFiles(root) { free ?: 0L }
            fun estimate(name: String) = if (!target.payload) null else runCatching {
                files.estimate(context.assets.open("runtime/$name").bufferedReader().use { it.readText() })
            }.getOrNull()
            return DeviceReport(target.virtual, Build.VERSION.RELEASE, target.abi,
                info.totalMem.takeIf { it > 0 }, free, LinuxLabReport.read(context.filesDir, target.debug, target.virtual),
                target, info.availMem.takeIf { it > 0 }, cores,
                profile(context, info, cores, power, free),
                power.charging, power.temperature, power.thermal,
                context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true,
                estimate("terminal.txt"), estimate("manifest.txt"), storage?.totalBytes,
                stagedInstall = BuildConfig.RUNTIME_BASE.isNotEmpty() && SetupReadiness.hasStagedInstall(root))
        }
    }
}
