package dev.emocio

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "EmocioVM"

/** Process-scoped to survive activity recreation. Only the explicit UI action starts a VM. */
object LocalRuntime {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var current: Session? = null
    private val listeners = mutableSetOf<(LocalState) -> Unit>()
    var state = LocalState(LocalPhase.IDLE)
        private set

    fun available(context: Context): Boolean =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            DeviceCheck.isVirtual(Build.HARDWARE, Build.MODEL, Build.FINGERPRINT) &&
            Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
            Os.sysconf(OsConstants._SC_PAGESIZE) == 4096L &&
            File(context.applicationInfo.nativeLibraryDir, "liblaunch.so").isFile

    fun installed(context: Context) = File(context.noBackupFilesDir, "runtime/installed").isFile

    fun observe(callback: (LocalState) -> Unit) { listeners.add(callback) }
    fun detach(callback: (LocalState) -> Unit) { listeners.remove(callback) }

    private fun publish(next: LocalState) {
        state = next
        listeners.toList().forEach { it(next) }
    }

    fun start(context: Context) {
        if (current != null || !available(context)) return
        val session = Session(context.applicationContext)
        current = session
        publish(LocalState(LocalPhase.INSTALLING))
        worker.execute {
            val result = session.run { next ->
                main.post { if (current === session && !session.cancelled) publish(next) }
            }
            main.post {
                current = null
                publish(if (session.cancelled) LocalState(LocalPhase.STOPPED) else result)
            }
        }
    }

    fun stop() {
        val session = current ?: return
        publish(LocalState(LocalPhase.STOPPING))
        session.stop()
    }
}

private class Session(context: Context) {
    private val assets = context.assets
    @Volatile var cancelled = false
        private set
    @Volatile private var child: Process? = null
    @Volatile private var deadline = Long.MAX_VALUE
    @Volatile private var timedOut = false
    private val root = File(context.noBackupFilesDir, "runtime")
    private val native = File(context.applicationInfo.nativeLibraryDir)

    fun stop() {
        cancelled = true
        child?.destroyForcibly()
    }

    private fun checkRunning() {
        if (cancelled) throw InterruptedException()
    }

    private fun asset(name: String) = assets.open("runtime/$name")
    private fun text(name: String) = asset(name).bufferedReader().use { it.readText() }

    fun run(report: (LocalState) -> Unit): LocalState {
        val timer = Executors.newSingleThreadScheduledExecutor()
        try {
            val started = SystemClock.uptimeMillis()
            Log.i(TAG, "Starting under UID ${android.os.Process.myUid()}")
            if (!root.isDirectory && !root.mkdirs()) throw IOException("Runtime storage")
            var last = -1
            RuntimeFiles(root) { android.os.StatFs(root.path).availableBytes }.install(text("manifest.txt"), ::asset) { percent ->
                checkRunning()
                if (percent != last) report(LocalState(LocalPhase.INSTALLING, percent))
                last = percent
            }
            checkRunning()
            report(LocalState(LocalPhase.BOOTING))
            val process = launch()
            child = process
            checkRunning()
            val events = GuestEvents()
            deadline = SystemClock.uptimeMillis() + 480_000
            timer.scheduleWithFixedDelay({
                if (SystemClock.uptimeMillis() > deadline) {
                    timedOut = true
                    process.destroyForcibly()
                }
            }, 5, 5, TimeUnit.SECONDS)
            var lastLine = ""
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    checkRunning()
                    lastLine = line.take(180)
                    Log.i(TAG, "${SystemClock.uptimeMillis() - started}ms $lastLine")
                    val phase = events.accept(line)
                    if (phase == LocalPhase.READY || line == "AC ALIVE")
                        deadline = SystemClock.uptimeMillis() + 85_000
                    if (phase != null) report(LocalState(phase))
                }
            }
            throw IOException("QEMU ${process.waitFor()} $lastLine")
        } catch (e: NoRuntimeSpace) {
            return LocalState(LocalPhase.NO_SPACE)
        } catch (e: Exception) {
            if (!cancelled) Log.e(TAG, "Session ended", e)
            return LocalState(LocalPhase.FAILED, detail = if (timedOut) "Timeout" else e.message.orEmpty())
        } finally {
            timer.shutdownNow()
            child?.let {
                if (it.isAlive) it.destroyForcibly()
                it.waitFor()
            }
            child = null
            Log.i(TAG, "Session closed")
        }
    }

    private fun launch(): Process {
        // Resolve musl sonames through links to read-only APK libraries after every APK update.
        val links = File(root, "libs")
        if (!links.isDirectory && !links.mkdir()) throw IOException("Library directory")
        for (line in text("libraries.txt").trim().lines()) {
            val (alias, name) = line.split(" ")
            require(alias.matches(Regex("lib[a-zA-Z0-9_+.\\-]+")) && name.matches(Regex("lib[a-z0-9]+\\.so")))
            val target = File(native, name)
            if (!target.isFile) throw IOException("Missing $name")
            val link = File(links, alias)
            Files.deleteIfExists(link.toPath())
            Os.symlink(target.path, link.path)
        }
        checkRunning()
        val cmd = listOf(
            File(native, "liblaunch.so").path, android.os.Process.myPid().toString(),
            File(native, "libloader.so").path, "--library-path", links.path,
            "--preload", File(native, "libandroidhost.so").path, File(native, "libqemu.so").path,
            "-nodefaults", "-display", "none", "-monitor", "none", "-serial", "stdio", "-no-reboot",
            "-machine", "virt,gic-version=3", "-accel", "tcg,thread=multi", "-cpu", "cortex-a72",
            "-smp", "2", "-m", "1536", "-nic", "none", "-kernel", "Image", "-initrd", "initrd",
            "-append", "console=ttyAMA0 earlycon panic=1 loglevel=4",
            "-device", "virtio-rng-device", "-drive", "file=linux.ext4,if=none,id=os,format=raw,snapshot=on",
            "-device", "virtio-blk-device,drive=os"
        )
        return ProcessBuilder(cmd).directory(root).redirectErrorStream(true).apply {
            environment().apply {
                clear()
                put("HOME", root.path)
                put("TMPDIR", root.path)
                put("QEMU_MODULE_DIR", native.path)
            }
        }.start()
    }
}
