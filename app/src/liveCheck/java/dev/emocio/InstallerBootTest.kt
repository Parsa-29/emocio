package dev.emocio

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only installerLab with the local feed or a separately provisioned pilot AVD. */
class InstallerBootTest {
    @Test fun runLab() {
        val args = InstrumentationRegistry.getArguments()
        val scenario = args.getString("installCase")
        assumeTrue(BuildConfig.INSTALLER_LAB && scenario in setOf("first", "resume", "offline", "checks"))
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val onboarding = BuildConfig.SELF_SERVICE
        check(ctx.packageName == when {
            onboarding -> "dev.emocio.onboardinglab"
            BuildConfig.ENROLLMENT_LAB -> "dev.emocio.enrollmentlab"
            BuildConfig.PRODUCTION_RELAY -> "dev.emocio.pilotavd"
            else -> "dev.emocio.installerlab"
        })
        if (onboarding) ctx.getSharedPreferences("ui", 0).edit()
            .putString("locale", if (scenario == "offline") "ka" else "en").commit()
        val activity = inst.startActivitySync(Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity

        fun await(label: String, predicate: () -> Boolean) {
            val start = SystemClock.elapsedRealtime()
            val budget = when (label) {
                // This wait includes catalog, transfer and verification. The runtime's own
                // boot watchdog starts after those stages and remains authoritative.
                "boot" -> if (onboarding) 1_200_000 else 900_000
                "login preview", "closed preview", "return to status" -> 30_000
                else -> 480_000
            }
            while (SystemClock.elapsedRealtime() - start < budget) {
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
        fun openTerminal(action: () -> Unit): TerminalActivity {
            // A monitor can observe both creation and resume. Never reuse it for another activity.
            val monitor = inst.addMonitor(TerminalActivity::class.java.name, null, false)
            try {
                action()
                return monitor.waitForActivityWithTimeout(30000) as? TerminalActivity
                    ?: error("Terminal did not open")
            } finally {
                inst.removeMonitor(monitor)
            }
        }
        val automatic = if (!onboarding && scenario != "checks")
            inst.addMonitor(TerminalActivity::class.java.name, null, false) else null
        try {
            val root = ctx.noBackupFilesDir.resolve("runtime")
            val active = root.resolve("active")
            val installed = active.isFile
            val checks = scenario == "checks"
            if (scenario == "offline") check(installed)
            val needsSetup = onboarding && !root.resolve("agents-ready-v1").isFile
            tap(when {
                checks -> R.string.installer_checks
                SetupJournal(root).pending() == RestartSetup.INSTALL -> R.string.resume_install
                installed -> R.string.shell_start
                onboarding && RelayEnrollment.registered(ctx.noBackupFilesDir) -> R.string.onboard_install
                onboarding -> R.string.onboard_enter
                else -> R.string.installer_setup
            })
            if (BuildConfig.ENROLLMENT_LAB && !installed &&
                !RelayEnrollment.registered(ctx.noBackupFilesDir) && (onboarding || scenario == "resume")) {
                val code = java.net.URL("http://127.0.0.1:19446/fixture").openConnection().apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                }.getInputStream().bufferedReader().use { it.readText() }
                check(SealedCrypto.canonical(code, 32))
                inst.runOnMainSync {
                    val consent = checkNotNull(activity.registration)
                    check(consent.dialog.isShowing)
                    if (onboarding) {
                        consent.field.setText("wrong")
                        consent.dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                        check(consent.dialog.isShowing && consent.field.error != null)
                        check(!RelayEnrollment.registered(ctx.noBackupFilesDir))
                    }
                    consent.field.setText(code)
                    consent.dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                }
            }
            await("boot") {
                val state = LocalRuntime.state
                if (scenario == "first" && state.phase == LocalPhase.INSTALLING && state.detail == "retry") {
                    LocalRuntime.stop(ctx)
                    true
                } else if (state.phase == LocalPhase.NO_SPACE || state.phase == LocalPhase.FAILED) {
                    if (scenario == "first" && state.detail == "download") true
                    else error("Install failed ${state.phase} ${state.detail}")
                } else state.phase == LocalPhase.READY
            }
            if (scenario == "first") {
                check(!active.exists() && root.resolve("downloads").listFiles()!!.any { it.length() == 4194304L })
                check(root.listFiles()!!.none { it.name.startsWith("guest-") && it.resolve("linux.ext4").exists() })
                return
            }
            check(active.isFile && LocalRuntime.state.terminal == !checks)
            if (!checks) {
                check(SetupJournal(root).pending() == null)
                if (RuntimeCatalog.verify(active.readText(), BuildConfig.RUNTIME_KEY).version >= 3L) {
                    await("dashboard") {
                        val status = LocalRuntime.state.dashboard
                        status?.codex?.installed == true && (!onboarding || status.claude?.installed == true)
                    }
                    check(LocalRuntime.state.dashboard?.codex?.credentials == false)
                }
                if (onboarding) {
                    check(root.resolve("agents-ready-v1").isFile)
                    check((LocalRuntime.state.detail == "ok") == needsSetup)
                    for ((label, agent) in listOf(R.string.onboard_login_codex to "codex",
                            R.string.onboard_login_claude to "claude")) {
                        val preview = openTerminal { tap(label) }
                        await("login preview") { preview.studio.dialog?.isShowing == true }
                        inst.runOnMainSync {
                            val box = checkNotNull(preview.studio.dialog)
                            check(box.findViewById<android.widget.TextView>(android.R.id.message)!!
                                .text.contains("emocio login $agent"))
                            box.cancel()
                            preview.finish()
                        }
                        await("closed preview") { preview.isDestroyed }
                    }
                }
                val terminal = if (onboarding) openTerminal { tap(R.string.shell_open) }
                    else checkNotNull(automatic).waitForActivityWithTimeout(30000)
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
                val probe = if (scenario == "offline") "grep -qx preserved /projects/.installer-probe"
                    else "git --version && python3 --version && codex --version && echo preserved >/projects/.installer-probe && sync"
                val script = if (onboarding) "claude --version && codex --version && $probe" else probe
                val out = StringBuilder()
                inst.runOnMainSync {
                    TerminalIO.attach({ out.append(it.decodeToString()) })
                    TerminalIO.write(("(" + script + ") && echo EMOCIO''PASS || echo EMOCIO''FAIL\r").toByteArray())
                }
                await("terminal") { out.contains("EMOCIOPASS") || out.contains("EMOCIOFAIL") }
                inst.runOnMainSync {
                    check(out.contains("EMOCIOPASS"))
                    if (onboarding) {
                        // Print only the matched versions. Earlier boot messages can include kernel versions.
                        fun version(pattern: String) = checkNotNull(Regex(pattern).find(out)).groupValues[1]
                        val claude = version("""(\d+\.\d+\.\d+)\s+\(Claude Code\)""")
                        val codex = version("""codex-cli\s+(\d+\.\d+\.\d+)""")
                        inst.sendStatus(2, android.os.Bundle().apply {
                            putString("stream", "\nverifiedCLIs Claude=$claude Codex=$codex\n")
                        })
                    }
                }
            }
        } finally {
            automatic?.let { inst.removeMonitor(it) }
            if (LocalRuntime.state.serviceActive) {
                inst.runOnMainSync { LocalRuntime.stop(ctx) }
                await("clean unmount") { LocalRuntime.state.phase == LocalPhase.STOPPED }
            }
            inst.runOnMainSync { activity.finish() }
        }
    }
}
