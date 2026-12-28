package dev.emocio

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only the disposable installerLab build and the synthetic local feed. */
class InstallerBootTest {
    @Test fun runLab() {
        val args = InstrumentationRegistry.getArguments()
        val scenario = args.getString("installCase")
        assumeTrue(BuildConfig.INSTALLER_LAB && scenario in setOf("first", "resume", "offline", "checks"))
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(ctx.packageName == "dev.emocio.installerlab")
        val activity = inst.startActivitySync(Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity

        fun await(label: String, predicate: () -> Boolean) {
            val start = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - start < 480000) {
                var done = false
                inst.runOnMainSync { done = predicate() }
                if (done) return
                SystemClock.sleep(250)
            }
            error("Timeout $label at ${LocalRuntime.state.phase}")
        }
        fun tap(id: Int) {
            fun button(v: View): Button? {
                if (v is Button && v.isEnabled && v.text == activity.getString(id)) return v
                if (v is ViewGroup) for (i in 0 until v.childCount) button(v.getChildAt(i))?.let { return it }
                return null
            }
            await("action") { button(activity.window.decorView)?.performClick() == true }
        }
        val opened = inst.addMonitor(TerminalActivity::class.java.name, null, false)
        try {
            val root = ctx.noBackupFilesDir.resolve("runtime")
            val active = root.resolve("active")
            val installed = active.isFile
            val checks = scenario == "checks"
            if (scenario == "offline") check(installed)
            tap(when {
                checks -> R.string.installer_checks
                installed -> R.string.shell_start
                else -> R.string.installer_setup
            })
            await("boot") {
                val state = LocalRuntime.state
                if (state.phase == LocalPhase.NO_SPACE || state.phase == LocalPhase.FAILED) {
                    if (scenario == "first" && state.detail == "download") true
                    else error("Install failed ${state.phase} ${state.detail}")
                } else state.phase == LocalPhase.READY
            }
            if (scenario == "first") {
                check(!active.exists() && root.resolve("downloads").listFiles()!!.any { it.length() == 4194304L })
                check(!root.resolve("guest-1/linux.ext4").exists())
                return
            }
            check(active.isFile && LocalRuntime.state.terminal == !checks)
            if (!checks) {
                val terminal = inst.waitForMonitorWithTimeout(opened, 30000)
                check(terminal is TerminalActivity) { "Terminal did not open after setup" }
                inst.runOnMainSync {
                    fun back(v: View): View? {
                        if (v.contentDescription == terminal.getString(R.string.terminal_return)) return v
                        if (v is ViewGroup) for (i in 0 until v.childCount) back(v.getChildAt(i))?.let { return it }
                        return null
                    }
                    check(back(terminal.window.decorView)?.performClick() == true)
                }
                await("return to status") { terminal.isDestroyed }
                if (scenario == "offline") {
                    inst.runOnMainSync {
                        val guide = activity.setupGuide()
                        try {
                            val message = guide.findViewById<android.widget.TextView>(android.R.id.message)!!
                            check(message.text.startsWith(activity.getString(R.string.setup_position, 1))) {
                                "Guide should start on step 1 even with a running terminal"
                            }
                        } finally { guide.dismiss() }
                    }
                    tap(R.string.home_menu)
                    inst.runOnMainSync {
                        fun home(v: View): Boolean {
                            if (v is android.widget.TextView && v.text == activity.getString(R.string.home_title)) return true
                            return v is ViewGroup && (0 until v.childCount).any { home(v.getChildAt(it)) }
                        }
                        check(home(activity.window.decorView))
                        check(!activity.isFinishing && LocalRuntime.state.phase == LocalPhase.READY)
                    }
                }
                val script = if (scenario == "offline") "grep -qx preserved /projects/.installer-probe"
                    else "git --version && python3 --version && codex --version && echo preserved >/projects/.installer-probe && sync"
                val out = StringBuilder()
                inst.runOnMainSync {
                    TerminalIO.attach({ out.append(it.decodeToString()) })
                    TerminalIO.write(("(" + script + ") && echo EMOCIO''PASS || echo EMOCIO''FAIL\r").toByteArray())
                }
                await("terminal") { out.contains("EMOCIOPASS") || out.contains("EMOCIOFAIL") }
                inst.runOnMainSync { check(out.contains("EMOCIOPASS")) }
            }
        } finally {
            inst.removeMonitor(opened)
            if (LocalRuntime.state.serviceActive) {
                inst.runOnMainSync { LocalRuntime.stop(ctx) }
                await("clean unmount") { LocalRuntime.state.phase == LocalPhase.STOPPED }
            }
            inst.runOnMainSync { activity.finish() }
        }
    }
}
