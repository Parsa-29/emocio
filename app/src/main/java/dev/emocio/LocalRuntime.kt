package dev.emocio

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "EmocioVM"

private fun bootCount(context: Context) = runCatching {
    android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT)
}.getOrDefault(-1)

private fun terminalDisk(root: File): TerminalDisk {
    val stat = Os.lstat(File(root, "terminal.ext4").path)
    check(android.system.OsConstants.S_ISREG(stat.st_mode) && stat.st_size > 0)
    return TerminalDisk(stat.st_dev, stat.st_ino, stat.st_size)
}

/** Process-scoped to survive activity recreation. A VM starts from the UI or a previously approved terminal boot. */
object LocalRuntime {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var current: Session? = null
    private var pendingRecovery: Runnable? = null
    private val listeners = mutableSetOf<(LocalState) -> Unit>()
    @Volatile var state = LocalState(LocalPhase.IDLE)
        private set

    fun available(context: Context) = DeviceReport.target(context).blocker() == null

    // Process-local, numeric results from the last completed terminal boot only.
    @Volatile var latestBenchmark: BootBenchmark? = null
        private set

    internal fun serverStatus() = current?.serverStatus()

    internal fun appliedBudget() = current?.budget?.applied

    internal fun protect(context: Context, level: Int) {
        val session = current
        val unregulated = session?.isTerminal != true || state.phase != LocalPhase.READY
        if (level >= 3 || (unregulated && level >= 2)) {
            if (state.phase != LocalPhase.STOPPING) stop(context)
            session?.boundShutdown(level == 4)
        } else if (!unregulated && session != null && !session.cancelled) {
            session.applyBudget(level)
        }
    }

    internal fun checkBudget(context: Context, budget: GuestBudget) {
        val session = current ?: return
        if (session.budget === budget && !session.cancelled && budget.expired(SystemClock.elapsedRealtime())) {
            stop(context)
            session.boundShutdown(false)
        }
    }

    internal fun guestLoad() = current?.load?.fresh(SystemClock.elapsedRealtime())

    fun installed(context: Context) = File(context.noBackupFilesDir,
        if (BuildConfig.RUNTIME_BASE.isEmpty()) "runtime/installed" else "runtime/active").isFile

    fun observe(callback: (LocalState) -> Unit) { listeners.add(callback) }
    fun detach(callback: (LocalState) -> Unit) { listeners.remove(callback) }

    private fun publish(next: LocalState) {
        state = next.copy(alwaysOn = auto != null)
        val snapshot = state
        listeners.toList().forEach { it(snapshot) }
    }

    private var checkpoint: RuntimeCheckpoint? = null
    private data class Resume(val mode: RecoveryMode, val disk: TerminalDisk?)
    private var resume: Resume? = null

    private fun disarm(context: Context) {
        // A Stop action may arrive before any start in this process.
        (checkpoint ?: RuntimeCheckpoint(context.noBackupFilesDir.resolve("runtime"))).clear()
    }

    // Only the foreground activity may consume this one-shot marker. An OS boot,
    // foreground-service restart or plain pending-setup hint cannot start Linux.
    internal fun recoverInterrupted(context: Context) {
        if (state.phase != LocalPhase.IDLE || pendingAuto != null || !available(context)) return
        val root = context.noBackupFilesDir.resolve("runtime")
        val record = RuntimeCheckpoint(root)
        if (!Files.isDirectory(root.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        if (AlwaysOn.enabled(context) || trustUpdates != 0 ||
            (BuildConfig.DEVICE_ENROLLMENT && (!RelayEnrollment.registered(context.noBackupFilesDir) ||
                !RelayIdentity.present(context.noBackupFilesDir)))) {
            record.clear()
            return
        }
        val disk = runCatching { terminalDisk(root) }.getOrNull()
        val mode = record.take(bootCount(context), SystemClock.elapsedRealtime(), disk,
            SetupJournal(root).pending(), installed(context)) ?: return
        if (mode == RecoveryMode.TERMINAL && BuildConfig.SELF_SERVICE &&
            !managedRuntimeReady(context.noBackupFilesDir, true)) return
        requestStart(context, true, mode == RecoveryMode.UPDATE, Resume(mode, disk))
    }

    fun start(context: Context, terminal: Boolean = false, update: Boolean = false) =
        requestStart(context, terminal, update, null)

    private fun requestStart(context: Context, terminal: Boolean, update: Boolean, interrupted: Resume?) {
        if (current != null || state.serviceActive || !available(context)) return
        disarm(context)
        if (ThermalGuard.refresh(context) >= 2) {
            if (auto != null || AlwaysOn.enabled(context)) disableAuto(context)
            return
        }
        checkpoint = if (terminal && interrupted == null && auto == null)
            RuntimeCheckpoint(context.noBackupFilesDir.resolve("runtime")) else null
        resume = interrupted
        pendingAuto = null
        publish(LocalState(LocalPhase.INSTALLING, terminal = terminal))
        try {
            context.startForegroundService(Intent(context, RuntimeService::class.java)
                .putExtra("update", update)
                .setAction(if (terminal) RuntimeService.TERMINAL else RuntimeService.START))
        } catch (_: IllegalStateException) {
            publish(LocalState(LocalPhase.FAILED, detail = "Foreground start unavailable", terminal = terminal, retryUpdate = update))
        } catch (_: SecurityException) {
            publish(LocalState(LocalPhase.FAILED, detail = "Foreground start denied", terminal = terminal, retryUpdate = update))
        }
    }

    internal fun startSession(context: Context, terminal: Boolean = false, update: Boolean = false) {
        if (current != null || pendingRecovery != null || !available(context)) return
        // An old service intent is never authorization for a fresh process to boot.
        if (state.phase != LocalPhase.INSTALLING && state.phase != LocalPhase.STOPPING) return
        val interrupted = resume
        resume = null
        launchSession(context, terminal, TerminalRecovery(), interrupted?.disk, update,
            resumeSetup = interrupted?.mode == RecoveryMode.INSTALL || interrupted?.mode == RecoveryMode.UPDATE)
    }

    private fun launchSession(context: Context, terminal: Boolean, recovery: TerminalRecovery,
                              disk: TerminalDisk?, update: Boolean = false, resumeSetup: Boolean = false) {
        if (ThermalGuard.refresh(context) >= 2 || state.phase == LocalPhase.STOPPING) {
            checkpoint?.clear()
            if (auto != null || AlwaysOn.enabled(context)) disableAuto(context)
            publish(LocalState(LocalPhase.STOPPED, terminal = terminal))
            return
        }
        if (terminal) latestBenchmark = null
        val session = Session(context.applicationContext as android.app.Application, terminal, disk, update,
            checkpoint, resumeSetup)
        TerminalIO.bind(session.pty)
        current = session
        publish(LocalState(LocalPhase.INSTALLING, terminal = terminal))
        worker.execute {
            val result = session.run({ line, fixture -> guest(session, line, fixture) }) { next ->
                main.post {
                    if (current !== session || session.cancelled) return@post
                    if (terminal && next.phase == LocalPhase.READY) latestBenchmark = session.benchmark
                    publish(next.copy(terminal = terminal))
                    if (next.phase == LocalPhase.READY) {
                        protect(context, ThermalGuard.level)
                        if (terminal && !session.cancelled) auto?.start()
                    }
                }
            }
            main.post {
                if (current !== session) return@post
                pendingAuto = null
                pendingSealed = null
                val saved = session.disk
                val delay = recovery.nextDelay(terminal, session.ready,
                    state.phase == LocalPhase.STOPPING || session.acknowledged || saved == null, result.phase)
                // A permanent exit must close the offer with Stop. Only a scheduled
                // replacement should look like transient loss to the trusted browser.
                if (delay != null) auto?.pause()
                current = null
                web = null
                TerminalIO.bind(null)
                if (delay == null || saved == null) {
                    checkpoint?.clear()
                    if (auto != null) disableAuto(context)
                    publish(result.copy(terminal = terminal, retryUpdate = update && !session.ready))
                    return@post
                }

                // Keep the same foreground service. Only the disk crosses the session boundary.
                val retry = object : Runnable {
                    override fun run() {
                        if (pendingRecovery !== this) return
                        pendingRecovery = null
                        if (!available(context)) {
                            checkpoint?.clear()
                            if (auto != null) disableAuto(context)
                            publish(LocalState(LocalPhase.FAILED, terminal = true))
                            return
                        }
                        launchSession(context, true, recovery, saved)
                    }
                }
                pendingRecovery = retry
                main.postDelayed(retry, delay)
                Log.i(TAG, "Terminal recovery scheduled in ${delay}ms")
                publish(LocalState(LocalPhase.INSTALLING, terminal = true))
            }
        }
    }

    fun send(command: String) {
        val session = current ?: return
        if (state.terminal || state.phase != LocalPhase.READY || state.project.busy || !state.agent.allows(command)) return
        if (command == "RUN" && ThermalGuard.level >= 2) return
        publish(state.copy(agent = state.agent.request(command)))
        session.send(command)
    }

    fun project(op: String, args: Map<String, Any> = emptyMap()): Boolean {
        val session = current ?: return false
        if (state.terminal || state.phase != LocalPhase.READY || !state.agent.canBrowse ||
            !state.project.allows(op, state.agent.allows("LOGOUT"))) return false
        if (ThermalGuard.level >= 2 && op in setOf("open", "run")) return false
        val next = state.project.start(op)
        val wire = next.command(args)
        if (wire.length > 16000) return false
        session.response = next
        publish(state.copy(project = next))
        session.send(wire)
        return true
    }

    fun cancelProject() {
        if (!state.project.canCancel) return
        publish(state.copy(project = state.project.copy(cancelling = true)))
        current?.send("CANCEL_PROJECT")
    }

    private fun guest(session: Session, line: String, fixture: String) {
        if (session.isTerminal) {
            if (line.startsWith("EMOCIO_PERF ")) {
                val load = session.load
                val busy = load?.busy == true
                main.post {
                    if (session === current && !session.cancelled && state.phase == LocalPhase.READY &&
                        busy != state.terminalBusy) publish(state.copy(terminalBusy = busy))
                }
                return
            }
            val info = AgentDashboard.parse(line) ?: return
            main.post {
                if (session === current && !session.cancelled && state.phase == LocalPhase.READY)
                    publish(state.copy(dashboard = info))
            }
            return
        }
        // The serial reader owns the response stream for one command. Keep JSON,
        // base64, and diff assembly off the input thread and publish in wire order.
        val update = if (line.startsWith("AC PROJECT ")) {
            try {
                session.response.receive(line.removePrefix("AC PROJECT ")).also { session.response = it }
            } catch (_: Exception) {
                session.abort()
                return
            }
        } else null
        main.post {
            if (session !== current || session.cancelled || state.phase != LocalPhase.READY) return@post
            try {
                if (update != null) {
                    if (state.project.id != update.id) return@post
                    val result = if (update.busy && state.project.cancelling)
                        update.copy(cancelling = true) else update
                    publish(state.copy(project = result))
                    return@post
                }
                val agent = state.agent.receive(line, fixture)
                if (agent.status == AgentPhase.LOGOUT && state.agent.status == AgentPhase.CANCELLING)
                    session.send("LOGOUT")
                if (line.startsWith("AC WORK ")) session.exportSample(line)
                Log.i(TAG, "Agent ${agent.status} ${agent.commit.take(10)} fixed=${agent.fixed}")
                publish(state.copy(agent = agent))
            } catch (_: IllegalStateException) {
                session.abort()
            }
        }
    }

    private var web: WebEndpoint? = null

    internal val pairingCode get() = when (val currentWeb = web) {
        is DirectTerminal -> currentWeb.code
        is RemoteTerminal -> currentWeb.code
        else -> null
    }

    fun startBrowser(context: Context) = browserSession(context, null, null)

    fun startRemote(context: Context, origin: String, enrollment: String) {
        if (!RemoteTerminal.validOrigin(origin) || !Regex("[0-9]{12}").matches(enrollment)) return
        browserSession(context, origin, enrollment)
    }

    internal val sealedPairingUrl get() = (web as? SealedTerminal)?.pairingUrl

    private var pendingSealed: Any? = null

    private var auto: AutoRelay? = null
    private var pendingAuto: Any? = null

    private fun canEnable() = auto == null && pendingSealed == null && web == null &&
        trustUpdates == 0 && (!state.serviceActive ||
            (state.terminal && state.phase == LocalPhase.READY && !state.webEnabled))

    internal fun resumeAfterBoot(context: Context, done: () -> Unit) {
        if (!AlwaysOn.enabled(context)) return done()
        prepareAuto(context, true) { done() }
    }

    internal fun configureAlwaysOn(context: Context, enabled: Boolean, done: (Boolean) -> Unit) {
        if (!AlwaysOn.supported(context)) return done(false)
        if (!enabled) {
            disableAuto(context)
            return done(true)
        }
        prepareAuto(context.applicationContext, false, done)
    }

    private fun prepareAuto(context: Context, boot: Boolean, done: (Boolean) -> Unit) {
        fun tooHot(): Boolean {
            if (ThermalGuard.refresh(context) < 2) return false
            if (boot) disableAuto(context)
            return true
        }
        if (tooHot() || !available(context) || !canEnable() || pendingAuto != null) return done(false)
        val attempt = Any()
        pendingAuto = attempt
        trustWorker.execute {
            val identity = runCatching {
                check(TrustedDevices.list().isNotEmpty())
                val dir = context.noBackupFilesDir
                if (BuildConfig.DEVICE_ENROLLMENT) {
                    check(managedRuntimeReady(dir, BuildConfig.SELF_SERVICE))
                    HostedRelay.prepare(dir)
                } else RelayIdentity.load(dir) to null
            }.getOrNull()
            main.post {
                if (pendingAuto !== attempt) return@post done(false)
                pendingAuto = null
                if (tooHot() || identity == null || !canEnable() || (boot && !AlwaysOn.enabled(context))) {
                    if (boot && identity == null) AlwaysOn.set(context, false)
                    return@post done(false)
                }
                val relay = AutoRelay(context, identity.first, identity.second, { status, offline ->
                    publish(state.copy(browser = status, waitingNetwork = offline,
                        webEnabled = true, sealedAddress = auto?.address))
                }, { disableAuto(context) })
                checkpoint?.clear()
                auto = relay
                AlwaysOn.set(context, true)
                if (state.phase == LocalPhase.READY) relay.start() else start(context, terminal = true)
                if (!state.serviceActive) disableAuto(context)
                done(auto === relay)
            }
        }
    }

    private fun disableAuto(context: Context) {
        disarm(context)
        pendingAuto = null
        if (AlwaysOn.enabled(context)) AlwaysOn.set(context, false)
        val previous = auto
        auto = null
        previous?.close()
        if (previous != null) publish(state.copy(webEnabled = false, browser = BrowserStatus.OFF,
            waitingNetwork = false, sealedAddress = null))
    }

    private val trustWorker = Executors.newSingleThreadExecutor()
    // Mutations are initiated on the main thread. Do not publish a cached offer
    // while its keys are being updated, even when the VM is between sessions.
    private var trustUpdates = 0
    internal val trustRequest get() = (web as? SealedTerminal)?.trustRequest

    private fun updateTrust(done: (Boolean) -> Unit, operation: () -> Boolean) {
        trustUpdates++
        trustWorker.execute {
            val ok = runCatching(operation).getOrDefault(false)
            main.post {
                trustUpdates--
                done(ok)
            }
        }
    }

    internal fun approveTrust(request: SealedTerminal.TrustRequest, done: (Boolean) -> Unit) {
        val endpoint = web as? SealedTerminal ?: return done(false)
        updateTrust(done) {
            endpoint.approveTrust(request, TrustedDevices::add, TrustedDevices::remove)
        }
    }

    internal fun revokeTrust(context: Context, id: String, done: (Boolean) -> Unit) {
        disableAuto(context)
        // A live offer contains per-session keys for all its candidates. Retire
        // it locally before deleting an alias, even if the relay is unreachable.
        pendingSealed = null
        if (web is SealedTerminal) {
            web = null
            TerminalIO.disableWeb()
            publish(state.copy(webEnabled = false, browser = BrowserStatus.OFF, sealedAddress = null))
        }
        updateTrust(done) {
            TrustedDevices.remove(id)
            true
        }
    }

    fun startSealed(context: Context) {
        val hosted = context.resources.getBoolean(R.bool.hosted_relay)
        if (!hosted && !context.resources.getBoolean(R.bool.sealed_lab)) return
        if (pendingSealed != null || trustUpdates != 0 || auto != null) return
        val session = current ?: return
        if (!available(context) || !state.terminal || state.phase != LocalPhase.READY || state.webEnabled) return
        val request = Any()
        pendingSealed = request
        // The VM occupies the single worker for its entire lifetime.
        kotlin.concurrent.thread(name = "RelayIdentity") {
            val identity = runCatching {
                if (BuildConfig.DEVICE_ENROLLMENT) check(RelayEnrollment.registered(context.noBackupFilesDir))
                if (hosted) HostedRelay.prepare(context.noBackupFilesDir)
                else RelayIdentity.load(context.noBackupFilesDir) to null
            }.getOrNull()
            main.post {
                if (pendingSealed !== request) return@post
                pendingSealed = null
                if (current !== session || session.cancelled || state.webEnabled) return@post
                if (identity == null) publish(state.copy(browser = BrowserStatus.FAILED))
                else browserSession(context, null, null, identity)
            }
        }
    }

    private fun browserSession(context: Context, origin: String?, enrollment: String?,
                               identity: Pair<String, HostedRelay?>? = null) {
        if (auto != null) return
        if (!available(context) || !state.terminal || state.phase != LocalPhase.READY || state.webEnabled) return
        pendingSealed = null
        lateinit var endpoint: WebEndpoint
        val changed: (BrowserStatus) -> Unit = { status ->
            main.post {
                if (web === endpoint) publish(state.copy(browser = status))
            }
        }
        val ended: (BrowserStatus) -> Unit = { status ->
            main.post {
                if (web === endpoint) {
                    web = null
                    TerminalIO.disableWeb()
                    publish(state.copy(webEnabled = false, browser = status, remoteOrigin = null, sealedAddress = null))
                }
            }
        }
        val start: () -> Unit
        if (identity != null) {
            val encrypted = SealedTerminal(identity.first, changed, ended, identity.second, serverStatus = ::serverStatus)
            endpoint = encrypted
            start = encrypted::start
        } else if (origin == null) {
            val local = DirectTerminal(context.assets, changed, ended)
            endpoint = local
            start = local::start
        } else {
            val remote = RemoteTerminal(origin, requireNotNull(enrollment), changed, ended)
            endpoint = remote
            start = remote::start
        }
        if (!TerminalIO.enableWeb(endpoint)) return
        web = endpoint
        publish(state.copy(webEnabled = true, browser = BrowserStatus.STARTING, remoteOrigin = origin,
            sealedAddress = (endpoint as? SealedTerminal)?.address))
        start()
    }

    fun setWebEnabled(context: Context, enabled: Boolean) {
        if (auto != null) {
            if (!enabled) disableAuto(context)
            return
        }
        if (!state.terminal || state.phase != LocalPhase.READY || state.webEnabled == enabled) return
        pendingSealed = null
        if (enabled) {
            if (!available(context)) return
            val endpoint = WebTerminal(File(context.filesDir, "web.sock"))
            if (!TerminalIO.enableWeb(endpoint)) return
            web = endpoint
            endpoint.start {
                main.post {
                    if (web === endpoint) {
                        TerminalIO.disableWeb()
                        web = null
                        publish(state.copy(webEnabled = false))
                    }
                }
            }
        } else {
            TerminalIO.disableWeb()
            web = null
        }
        publish(state.copy(webEnabled = enabled, browser = BrowserStatus.OFF, remoteOrigin = null, sealedAddress = null))
    }

    fun stop(context: Context, preservePreference: Boolean = false) {
        disarm(context)
        pendingAuto = null
        if (!preservePreference && AlwaysOn.enabled(context)) AlwaysOn.set(context, false)
        auto?.let {
            auto = null
            it.close()
        }
        pendingSealed = null
        val session = current
        pendingRecovery?.let {
            pendingRecovery = null
            main.removeCallbacks(it)
            publish(LocalState(LocalPhase.STOPPED, terminal = true))
            return
        }
        if (session == null) {
            if (state.phase == LocalPhase.INSTALLING) publish(state.copy(phase = LocalPhase.STOPPING))
            return
        }
        web = null
        TerminalIO.disableWeb()
        publish(LocalState(LocalPhase.STOPPING, terminal = state.terminal, detail = state.detail))
        session.stop()
    }
}

data class BootBenchmark(val sample: GuestSample, val limits: GuestLimits, val bootMs: Long,
                         val measuredAt: Long, val virtual: Boolean)

private class Session(private val context: android.app.Application, private val terminal: Boolean,
                      private val expected: TerminalDisk?, private val update: Boolean,
                      private val checkpoint: RuntimeCheckpoint?, resumeSetup: Boolean) {
    val isTerminal get() = terminal
    var disk: TerminalDisk? = null
        private set
    var acknowledged = false
        private set

    private fun arm(mode: RecoveryMode, disk: TerminalDisk?) {
        checkpoint?.arm(mode, bootCount(context), SystemClock.elapsedRealtime(), disk)
    }

    var benchmark: BootBenchmark? = null
        private set
    @Volatile var response = ProjectState()
    private val assets = context.assets
    private val shutdown = ShutdownGate {
        // A synchronous idle account check in the guest can take up to 40 s.
        deadline = SystemClock.uptimeMillis() + 65_000
        send("STOP")
    }
    val cancelled get() = shutdown.cancelled
    @Volatile var load: GuestLoad? = null
        private set
    @Volatile private var readyAt = 0L

    fun serverStatus(): ByteArray? {
        if (!terminal || !ready || cancelled || child?.isAlive != true) return null
        val now = SystemClock.elapsedRealtime()
        val reading = DeviceReport.reading(context, load?.fresh(now))
        val disk = runCatching { android.os.StatFs(root.path).availableBytes / 1048576 }.getOrNull()
        return reading.serverStatus(disk, (now - readyAt) / 1000, ThermalGuard.level)
    }

    @Volatile private var child: Process? = null
    @Volatile private var deadline = Long.MAX_VALUE
    @Volatile private var timedOut = false
    private val root = File(context.noBackupFilesDir, "runtime")
    private val native = File(context.applicationInfo.nativeLibraryDir)
    private val journal = SetupJournal(root)
    private val agentReceipt = File(root, "agents-ready-v1")
    private val setup = BuildConfig.SELF_SERVICE && terminal && (expected == null || resumeSetup) &&
        RelayEnrollment.registered(context.noBackupFilesDir) &&
        !(agentReceipt.isFile && File(root, "terminal.ext4").isFile)

    private val commands = Executors.newSingleThreadExecutor()
    private val proof = RunStore(File(context.noBackupFilesDir, "trial-proof"))

    // An independent host check can read only the byte-validated exercise via run-as.
    // Never feed the exported copy back into the runtime.
    fun exportSample(line: String) {
        val sample = java.util.Base64.getDecoder().decode(line.substringAfterLast(' ')).decodeToString()
        try {
            commands.execute {
                try {
                    proof.write(sample)
                } catch (_: IOException) {
                    Log.w(TAG, "Sample export failed")
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Already exiting.
        }
    }

    private val tunnel = CodexTunnel(File(root, "net.sock"), terminal)
    private val profiles = if (terminal) LoginProfile.entries else emptyList()
    private val logins = profiles.map { ClaudeConnection(context, File(root, it.socket), it) }
    val pty = if (terminal) TerminalConnection(File(root, "pty.sock")) {
        // A failing transport still needs a clean unmount.
        Handler(Looper.getMainLooper()).post { if (child?.isAlive == true && !cancelled) stop() }
    } else null
    @Volatile var ready = false
        private set

    fun send(command: String) {
        try {
            commands.execute {
                val process = child ?: return@execute
                try {
                    process.outputStream.write((command + "\n").toByteArray())
                    process.outputStream.flush()
                } catch (_: IOException) {
                    abort()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Already exiting.
        }
    }

    val budget = GuestBudget()

    fun applyBudget(level: Int) {
        budget.request(level, SystemClock.elapsedRealtime())?.let(::send)
    }

    // Permit normal unmount first. This deadline is independent of serial heartbeats.
    @Volatile private var shutdownBy = Long.MAX_VALUE
    fun boundShutdown(critical: Boolean) {
        val delay = if (critical) 5_000L else 20_000L
        shutdownBy = minOf(shutdownBy, SystemClock.elapsedRealtime() + delay)
    }

    fun abort() { child?.destroyForcibly() }

    fun stop() = shutdown.stop()

    private fun checkRunning() {
        if (cancelled) throw InterruptedException()
    }

    private fun asset(name: String) = assets.open("runtime/$name")
    private fun text(name: String) = asset(name).bufferedReader().use { it.readText() }

    fun run(guest: (String, String) -> Unit, report: (LocalState) -> Unit): LocalState {
        var setupRejected = false
        val timer = Executors.newSingleThreadScheduledExecutor()
        try {
            if (!DeviceReport.payloadPresent(context)) return LocalState(LocalPhase.FAILED, detail = "payload")
            if (DeviceReport.limits(context) == null) return LocalState(LocalPhase.FAILED, detail = "memory")
            val started = SystemClock.uptimeMillis()
            Log.i(TAG, "Starting under UID ${android.os.Process.myUid()}")
            if (!root.isDirectory && !root.mkdirs()) throw IOException("Runtime storage")
            // Never let recovery create a fresh seed in place of a lost workspace.
            if (expected != null) check(terminalDisk(root) == expected)
            var last = -1
            var step = ""
            var sampled = 0L
            fun progress(kind: String, percent: Int, estimate: DownloadRate.Estimate? = null) {
                checkRunning()
                val now = SystemClock.elapsedRealtime()
                if (last != percent || kind != step || (estimate != null && now - sampled >= 1000)) {
                    sampled = now
                    last = percent
                    step = kind
                    report(LocalState(LocalPhase.INSTALLING, percent, kind, estimate = estimate))
                }
            }
            // Verifying a large installed guest can outlive the foreground process.
            if (terminal && !update && !setup && checkpoint != null && LocalRuntime.installed(context) &&
                root.resolve("terminal.ext4").exists()) arm(RecoveryMode.TERMINAL, terminalDisk(root))
            val prepared = if (BuildConfig.RUNTIME_BASE.isEmpty()) {
                RuntimeFiles(root) { android.os.StatFs(root.path).availableBytes }.install(
                    text(if (terminal) "terminal.txt" else "manifest.txt"), ::asset
                ) { progress("", it) }
                PreparedRuntime(root) {}
            } else {
                if (terminal && (update || setup || !root.resolve("active").isFile)) {
                    journal.begin(update)
                    val previous = if (root.resolve("terminal.ext4").exists()) terminalDisk(root) else null
                    arm(if (update) RecoveryMode.UPDATE else RecoveryMode.INSTALL, previous)
                }
                val feed = RuntimeFeed(root, BuildConfig.RUNTIME_BASE, BuildConfig.RUNTIME_KEY, ::checkRunning)
                feed.install(terminal, update, ::progress)
            }
            checkRunning()
            Log.i(TAG, "Runtime files ready in " + (SystemClock.uptimeMillis() - started) + "ms")
            report(LocalState(LocalPhase.BOOTING))
            val fixture = assets.open("shipping.py").bufferedReader().use { it.readText() }
            Files.deleteIfExists(File(root, "net.sock").toPath())
            if (terminal) {
                Files.deleteIfExists(File(root, "pty.sock").toPath())
                profiles.forEach { Files.deleteIfExists(File(root, it.socket).toPath()) }
            }
            val limits = DeviceReport.limits(context) ?: return LocalState(LocalPhase.FAILED, detail = "memory")
            if (android.os.StatFs(root.path).availableBytes < RuntimeResources.reserveBytes) throw NoRuntimeSpace()
            val boot = SystemClock.elapsedRealtime()
            if (terminal) {
                disk = terminalDisk(root)
                if (expected != null) check(disk == expected)
                if (BuildConfig.RUNTIME_BASE.isNotEmpty() && (update || setup || !root.resolve("active").isFile))
                    arm(if (update) RecoveryMode.UPDATE else RecoveryMode.INSTALL, disk)
                else arm(RecoveryMode.TERMINAL, disk)
            }
            checkRunning()
            if (ThermalGuard.level >= 2) return LocalState(LocalPhase.STOPPED)
            val process = launch(limits, prepared.images)
            child = process
            tunnel.start()
            logins.forEach { it.start() }
            pty?.start()
            val events = GuestEvents(terminal, limits, setup)
            // Software emulation can spend several minutes unpacking Claude Code.
            // Leave room for boot, both bounded checks and a clean shutdown.
            deadline = SystemClock.uptimeMillis() + if (setup) 780_000 else 480_000
            timer.scheduleWithFixedDelay({
                val now = SystemClock.elapsedRealtime()
                if (budget.expired(now) && !cancelled) {
                    Handler(Looper.getMainLooper()).post {
                        LocalRuntime.checkBudget(context, budget)
                    }
                }
                if (SystemClock.uptimeMillis() > deadline || now >= shutdownBy) {
                    timedOut = true
                    process.destroyForcibly()
                }
            }, 5, 5, TimeUnit.SECONDS)
            var reason = "Startup"
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    // Optional numeric side channel. Never log it or treat it as proof of liveness.
                    if (terminal && ready && line.startsWith("EMOCIO_PERF ")) {
                        load = GuestLoad.parse(line, SystemClock.elapsedRealtime())
                        guest(line, fixture)
                    } else if (terminal && ready && line.startsWith("EMOCIO_POWER ")) {
                        budget.reply(line)
                    } else if (line == "AC STOPPED" && (cancelled || terminal)) {
                        acknowledged = true
                        Log.i(TAG, "Workspace unmounted")
                    } else if ((!cancelled || !ready) && line.startsWith("AC ")) {
                        if (ready && terminal && line.startsWith("AC AGENTS ")) {
                            // Never route metadata through logs, terminal history or the browser.
                            guest(line, fixture)
                        } else if (ready && line != "AC ALIVE") {
                            // A guest-reported failure (including unmount) is not transport loss.
                            if (terminal) ready = false
                            if (terminal || line.startsWith("AC FAILED")) throw IOException()
                            guest(line, fixture)
                        } else {
                            if (line.matches(Regex("AC FAILED [a-z-]{1,24}")))
                                reason = line.removePrefix("AC FAILED ")
                            val phase = events.accept(line)
                            if (setupRejected && line.startsWith("AC AGENTS ")) return@forEach
                            if (phase == LocalPhase.READY && !cancelled) {
                                // A verified Linux boot survives an agent failure. Retry only the agents.
                                prepared.activate()
                                // Keep the shell private until setup completes.
                                if (events.setupFailed) {
                                    checkpoint?.clear()
                                    setupRejected = true
                                    shutdown.stop()
                                    shutdown.ready()
                                    return@forEach
                                }
                                if (setup) check(agentReceipt.createNewFile() || agentReceipt.isFile)
                                if (terminal && (update || journal.pending() == RestartSetup.INSTALL)) journal.clear()
                                if (terminal) arm(RecoveryMode.TERMINAL, disk)
                            }
                            if (terminal && phase == LocalPhase.READY) {
                                benchmark = BootBenchmark(checkNotNull(events.sample), limits,
                                    SystemClock.elapsedRealtime() - boot, System.currentTimeMillis(),
                                    DeviceReport.target(context).virtual)
                            }
                            if (phase == LocalPhase.READY || line == "AC ALIVE") {
                                deadline = SystemClock.uptimeMillis() + 85_000
                                if (!ready) readyAt = SystemClock.elapsedRealtime()
                                ready = true
                                shutdown.ready()
                            }
                            if (phase != null) {
                                reason = phase.name
                                report(LocalState(phase, detail = events.setupStep))
                            }
                            // Only ordered, fully validated boot and heartbeat markers reach Logcat.
                            Log.i(TAG, "${SystemClock.uptimeMillis() - started}ms $line")
                        }
                    }
                }
            }
            val exit = process.waitFor()
            if (setupRejected && acknowledged) return LocalState(LocalPhase.FAILED, detail = "setup")
            if (shutdown.cleanExit(acknowledged) || (terminal && acknowledged && exit == 0)) return LocalState(LocalPhase.STOPPED)
            Log.e(TAG, "VM exit $exit at $reason")
            return LocalState(LocalPhase.FAILED, detail = if (timedOut) "Timeout" else reason)
        } catch (e: InstallError) {
            return if (cancelled) LocalState(LocalPhase.STOPPED) else LocalState(LocalPhase.FAILED, detail = e.kind)
        } catch (e: NoRuntimeSpace) {
            return LocalState(LocalPhase.NO_SPACE)
        } catch (e: Exception) {
            if (cancelled && child == null) return LocalState(LocalPhase.STOPPED)
            Log.e(TAG, "Session ended (${e.javaClass.simpleName})")
            return LocalState(LocalPhase.FAILED, detail = if (timedOut) "Timeout" else "")
        } finally {
            if (terminal && cancelled && !setupRejected) journal.clear()
            timer.shutdownNow()
            commands.shutdownNow()
            logins.forEach { it.close() }
            pty?.close()
            tunnel.close()
            child?.let {
                if (it.isAlive) it.destroyForcibly()
                it.waitFor()
            }
            child = null
            Log.i(TAG, "Session closed")
        }
    }

    private fun launch(limits: GuestLimits, images: File): Process {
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
        val disk = if (terminal) "terminal.ext4" else "workspace.ext4"
        val boot = when {
            setup -> " emocio.terminal=1 emocio.setup=1 emocio.dashboard=1"
            terminal -> " emocio.terminal=1 emocio.dashboard=1 emocio.workspace=1"
            else -> ""
        }
        val cmd = listOf(
            File(native, "liblaunch.so").path, android.os.Process.myPid().toString(),
            File(native, "libloader.so").path, "--library-path", links.path,
            "--preload", File(native, "libandroidhost.so").path, File(native, "libqemu.so").path,
            "-nodefaults", "-display", "none", "-monitor", "none", "-serial", "stdio", "-no-reboot",
            "-machine", "virt,gic-version=3", "-accel", "tcg,thread=multi", "-cpu", "cortex-a72",
            "-smp", limits.cores.toString(), "-m", limits.ramMiB.toString(), "-nic", "none", "-kernel", images.resolve("Image").path, "-initrd", images.resolve("initrd").path,
            "-append", "console=ttyAMA0 earlycon panic=1 loglevel=4$boot",
            "-device", "virtio-rng-device", "-drive", "file=${images.resolve("linux.ext4").path},if=none,id=os,format=raw,snapshot=on",
            "-device", "virtio-blk-device,drive=os,serial=emocio-os",
            "-drive", "file=$disk,if=none,id=work,format=raw,cache=writethrough",
            "-device", "virtio-blk-device,drive=work,serial=emocio-work",
            "-chardev", "socket,id=tunnel,path=net.sock,server=on,wait=off",
            "-device", "virtio-serial-device",
            "-device", "virtserialport,chardev=tunnel,name=ac.net,nr=1"
        ) + if (terminal) listOf(
            "-chardev", "socket,id=pty,path=pty.sock,server=on,wait=off",
            "-device", "virtserialport,chardev=pty,name=ac.pty,nr=2"
        ) + profiles.flatMap { profile ->
            val name = profile.socket.removeSuffix(".sock")
            listOf(
                "-chardev", "socket,id=$name,path=${profile.socket},server=on,wait=off",
                "-device", "virtserialport,chardev=$name,name=ac.$name,nr=${profile.port}"
            )
        } else emptyList()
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
