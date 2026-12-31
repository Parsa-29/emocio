package dev.emocio

import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicitly requested only on the disposable Emocio_API_36. No real heating or agents. */
class ThermalRuntimeAndroidTest {
    @Test fun screenOffBudgetsAndStop() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("thermalLab") == "yes")
        val critical = args.getString("critical") == "yes"
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        if (args.getString("checkAuto") == "yes") check(AlwaysOn.supported(ctx))
        val power = ctx.getSystemService(PowerManager::class.java)
        check(ctx.packageName == "dev.emocio.uitest" && DeviceReport.target(ctx).virtual)
        check(!LocalRuntime.state.serviceActive && !power.isInteractive)
        fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
            inst.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
        check(shell("getprop ro.boot.qemu.avd_name").trim() == "Emocio_API_36")
        fun waitFor(label: String, seconds: Long = 30, test: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + seconds * 1000
            while (SystemClock.elapsedRealtime() < until) {
                check(!power.isInteractive)
                if (test()) return
                if (LocalRuntime.state.phase == LocalPhase.FAILED) break
                Thread.sleep(200)
            }
            error("$label phase=${LocalRuntime.state.phase} level=${ThermalGuard.level} quota=${LocalRuntime.appliedBudget()}")
        }
        fun start() = inst.runOnMainSync { LocalRuntime.start(ctx, terminal = true) }
        try {
            shell("cmd thermalservice override-status 0")
            shell("cmd battery set -f temp 310")
            start()
            waitFor("Linux", 300) { LocalRuntime.state.phase == LocalPhase.READY }
            check(LocalRuntime.latestBenchmark?.limits?.cores == 1)
            waitFor("unlimited") { LocalRuntime.appliedBudget() == 0 }
            check(!LocalRuntime.state.needsCpu)
            check(!shell("dumpsys power").lineSequence().any {
                it.contains("PARTIAL_WAKE_LOCK") && it.contains("Emocio:LinuxWork")
            })
            if (critical) {
                val marker = "QA" + System.nanoTime()
                val output = StringBuffer()
                val listen: (ByteArray) -> Unit = { output.append(it.decodeToString()) }
                try {
                    inst.runOnMainSync {
                        TerminalIO.attach(listen)
                        val script = "grep -q emocio-jobs /proc/self/cgroup && echo $marker''GROUP && " +
                            "test -S /run/ac-test.sock && echo $marker''SOCKET && " +
                            "emocio seed $marker && echo $marker''SEED && " +
                            "emocio where && echo $marker''START && emocio container --confirm"
                        TerminalIO.write(("($script) && echo $marker''PASS || echo $marker''FAIL\r").toByteArray())
                    }
                    waitFor("offline Docker in synthetic project", 380) {
                        output.contains(marker + "PASS") || output.contains(marker + "FAIL")
                    }
                    for (stage in listOf("GROUP", "SOCKET", "SEED", "START", "PASS")) {
                        check(output.contains(marker + stage)) { "Guest failed at $stage" }
                    }
                } finally {
                    inst.runOnMainSync { TerminalIO.detach(listen) }
                }
            }
            shell("cmd thermalservice override-status 1")
            waitFor("light") { LocalRuntime.appliedBudget() == 1 }
            shell("cmd battery set -f temp 405")
            waitFor("battery limit") { LocalRuntime.appliedBudget() == 2 }
            check(LocalRuntime.serverStatus()!!.decodeToString().contains("\"protection\":2"))
            if (AlwaysOn.supported(ctx)) inst.runOnMainSync { AlwaysOn.set(ctx, true) }
            shell(if (critical) "cmd thermalservice override-status 4" else "cmd thermalservice override-status 3")
            waitFor("stop") { LocalRuntime.state.phase == LocalPhase.STOPPED }
            check(ThermalGuard.level == (if (critical) 4 else 3))
            check(!AlwaysOn.enabled(ctx))
            if (AlwaysOn.supported(ctx)) {
                // Model a stored approval on a hot first unlock. No network or real reboot.
                inst.runOnMainSync {
                    AlwaysOn.set(ctx, true)
                    var finished = false
                    LocalRuntime.resumeAfterBoot(ctx) { finished = true }
                    check(finished && !AlwaysOn.enabled(ctx) && !LocalRuntime.state.serviceActive)
                }
            }
            check(!ctx.noBackupFilesDir.resolve("runtime/resume-v1").exists())
            shell("cmd thermalservice reset")
            shell("cmd battery reset -f")
            start()
            Thread.sleep(4000)
            check(LocalRuntime.state.phase == LocalPhase.STOPPED && ThermalGuard.level >= 3)
            check(!power.isInteractive)
        } finally {
            shell("cmd thermalservice reset")
            shell("cmd battery reset -f")
            inst.runOnMainSync {
                if (AlwaysOn.enabled(ctx)) AlwaysOn.set(ctx, false)
                if (LocalRuntime.state.serviceActive) LocalRuntime.stop(ctx)
            }
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (LocalRuntime.state.serviceActive && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
        }
    }
}
