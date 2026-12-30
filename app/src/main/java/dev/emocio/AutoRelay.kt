package dev.emocio

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.Closeable

/** Owns only the web endpoint. Losing a network never touches the running VM. */
internal class AutoRelay(
    context: Context,
    private val id: String,
    private val hosted: HostedRelay?,
    private val changed: (BrowserStatus, Boolean) -> Unit,
    private val stopped: () -> Unit
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val monitor = RelayMonitor(context, ::network)
    private val persistStop = AlwaysOn.stopWriter(context)
    private val policy = AlwaysOnPolicy()
    private val retry = Runnable { connect() }
    private var endpoint: SealedTerminal? = null
    private var started = false
    private var closed = false
    private var paused = false
    private var online = false
    val address = RelayIdentity.address(id, hosted != null, managed = BuildConfig.DEVICE_ENROLLMENT)

    /** Drop all per-session state before the VM is replaced. Keep observing network changes. */
    fun pause() {
        paused = true
        disconnect()
    }

    fun start() {
        if (closed) return
        if (started) {
            if (paused) {
                paused = false
                network(online)
            }
            return
        }
        started = true
        changed(BrowserStatus.STARTING, true)
        try {
            monitor.start()
        } catch (_: RuntimeException) {
            stopped()
        }
    }

    private fun network(online: Boolean) {
        if (closed) return
        this.online = online
        if (paused) return
        if (online) {
            policy.network(true)
            return connect()
        }
        disconnect()
        changed(BrowserStatus.STARTING, true)
    }

    private fun disconnect() {
        main.removeCallbacks(retry)
        policy.network(false)
        val old = endpoint
        endpoint = null
        if (old != null) {
            old.networkLost()
            TerminalIO.disableWeb()
        }
    }

    private fun connect() {
        if (closed || !policy.begin()) return
        lateinit var next: SealedTerminal
        next = SealedTerminal(id, { status ->
            main.post {
                if (endpoint === next) {
                    if (status == BrowserStatus.PAIR) policy.ready()
                    changed(status, false)
                }
            }
        }, { status ->
            main.post {
                // An authenticated relay Stop can race a network callback that
                // already detached this endpoint. It ends the whole opt-in.
                if (status == BrowserStatus.OFF && !closed) return@post stopped()
                if (endpoint === next) {
                    endpoint = null
                    TerminalIO.disableWeb()
                    val delay = policy.ended(status)
                    if (delay == null) stopped() else {
                        changed(BrowserStatus.STARTING, false)
                        main.postDelayed(retry, delay)
                    }
                }
            }
        }, hosted = hosted, automatic = true, serverStatus = LocalRuntime::serverStatus,
            persistStop = persistStop)
        if (!TerminalIO.enableWeb(next)) {
            next.close()
            return stopped()
        }
        endpoint = next
        changed(BrowserStatus.STARTING, false)
        next.start()
    }

    override fun close() {
        if (closed) return
        closed = true
        policy.cancel()
        main.removeCallbacks(retry)
        if (started) monitor.close()
        if (endpoint != null) {
            endpoint = null
            TerminalIO.disableWeb()
        }
    }
}
