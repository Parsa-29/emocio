package dev.emocio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.io.Closeable

/** Credential-encrypted app storage. Only the local emulator build may opt in. */
internal object AlwaysOn {
    private const val FLAG = "auto_terminal_v1"
    private fun prefs(context: Context) = context.getSharedPreferences("runtime", Context.MODE_PRIVATE)

    fun enabled(context: Context) = context.resources.getBoolean(R.bool.sealed_lab) &&
        prefs(context).getBoolean(FLAG, false)

    fun set(context: Context, enabled: Boolean) {
        check(context.resources.getBoolean(R.bool.sealed_lab))
        prefs(context).edit().putBoolean(FLAG, enabled).apply()
    }
}

class RuntimeBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !AlwaysOn.enabled(context) ||
            !LocalRuntime.available(context)) return
        val pending = goAsync()
        LocalRuntime.resumeAfterBoot(context.applicationContext) { pending.finish() }
    }
}

/** Registered only for a running, opted-in terminal. A new default network can
 * arrive before the old loss callback. Ignore events from the obsolete network. */
internal class RelayMonitor(
    context: Context,
    private val change: (Boolean) -> Unit
) : ConnectivityManager.NetworkCallback(), Closeable {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var current: Network? = null
    private var online = false
    private var closed = false

    fun start() = manager.registerDefaultNetworkCallback(this, Handler(Looper.getMainLooper()))

    override fun onAvailable(network: Network) {
        if (closed) return
        if (current != network) notify(false)
        current = network
    }

    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        if (current == network && !closed) {
            notify(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        }
    }

    override fun onLost(network: Network) {
        if (current != network || closed) return
        current = null
        notify(false)
    }

    private fun notify(available: Boolean) {
        if (online == available) return
        online = available
        change(available)
    }

    override fun close() {
        closed = true
        runCatching { manager.unregisterNetworkCallback(this) }
    }
}
