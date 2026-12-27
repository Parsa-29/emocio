package dev.emocio

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Destructive only to a test VM created in this process. Never attach to a primary guest. */
class TerminalRecoveryAndroidTest {
    @Test fun restoreSyncedDiskWithoutReplayingInput() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("terminalRecovery") == "yes")
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(ctx.packageName == "dev.emocio.uitest" && !LocalRuntime.state.serviceActive)
        val dir = File(ctx.noBackupFilesDir, "runtime")
        dir.mkdirs()
        // Keep this duplicate installation small on the test AVD.
        for (name in listOf("linux.ext4", "terminal.ext4")) {
            val file = File(dir, name)
            if (file.exists()) continue
            val tmp = File(dir, "sparse.part")
            RandomAccessFile(tmp, "rw").use { out ->
                out.setLength(0)
                GZIPInputStream(ctx.assets.open("runtime/$name.acimg"), 131072).use { input ->
                    val block = ByteArray(65536)
                    val zeros = ByteArray(block.size)
                    while (true) {
                        var n = 0
                        while (n < block.size) {
                            val count = input.read(block, n, block.size - n)
                            if (count < 0) break
                            n += count
                        }
                        if (n == 0) break
                        if (n == block.size && block.contentEquals(zeros)) out.seek(out.filePointer + n)
                        else out.write(block, 0, n)
                    }
                    out.setLength(out.filePointer)
                    out.fd.sync()
                }
            }
            check(tmp.renameTo(file))
        }

        fun until(label: String, condition: () -> Boolean) {
            repeat(900) {
                var ok = false
                inst.runOnMainSync { ok = condition() }
                if (ok) return
                val phase = LocalRuntime.state.phase
                check(phase != LocalPhase.FAILED && phase != LocalPhase.NO_SPACE) { "$label ended at $phase" }
                Thread.sleep(200)
            }
            error("Timeout $label at " + LocalRuntime.state.phase)
        }
        fun command(script: String) {
            val tag = "AC" + System.nanoTime()
            val output = StringBuilder()
            inst.runOnMainSync {
                TerminalIO.attach({ output.append(it.decodeToString()) })
                TerminalIO.write(("(" + script + ") && echo " + tag + "''PASS || echo " + tag + "''FAIL\r").toByteArray())
            }
            until("shell") { output.contains(tag + "PASS") || output.contains(tag + "FAIL") }
            inst.runOnMainSync { check(output.contains(tag + "PASS")) }
        }
        fun child(): Process {
            val session = LocalRuntime::class.java.getDeclaredField("current")
                .apply { isAccessible = true }.get(LocalRuntime)!!
            return session.javaClass.getDeclaredField("child").apply { isAccessible = true }.get(session) as Process
        }
        fun start() {
            inst.runOnMainSync { LocalRuntime.start(ctx, terminal = true) }
            until("boot") { LocalRuntime.state.phase == LocalPhase.READY }
        }
        fun stop() {
            inst.runOnMainSync { LocalRuntime.stop(ctx) }
            until("stop") { LocalRuntime.state.phase == LocalPhase.STOPPED }
            Thread.sleep(4000)
            check(LocalRuntime.state.phase == LocalPhase.STOPPED)
        }
        val marker = "/projects/recovery-" + System.nanoTime()
        try {
            start()
            command("echo once >>$marker && sync")
            val old = child()
            check(old.isAlive)
            val begin = SystemClock.elapsedRealtime()
            old.destroyForcibly()
            until("recovery") { LocalRuntime.state.phase == LocalPhase.READY && child() !== old }
            val ms = SystemClock.elapsedRealtime() - begin
            check(ms >= 3000 && !old.isAlive && child().isAlive)
            check(!LocalRuntime.state.webEnabled)
            command("test \"\$(cat $marker)\" = once && test -t 0")
            Log.i("ACRecoveryTest", "Recovered after ${ms}ms, synced marker once")
            stop()
            start()
            command("test \"\$(cat $marker)\" = once")
            // A Stop during the first backoff must cancel the pending restart.
            child().destroyForcibly()
            until("backoff") { LocalRuntime.state.phase == LocalPhase.INSTALLING }
            stop()
            Log.i("ACRecoveryTest", "Clean Stop, restart and Stop during retry passed")
        } finally {
            if (LocalRuntime.state.serviceActive) inst.runOnMainSync { LocalRuntime.stop(ctx) }
        }
    }
}
