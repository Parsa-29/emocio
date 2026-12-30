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

/** Separate lab and enrolled-device opt-ins in credential-encrypted app storage. */
internal object AlwaysOn {
    private val flag = if (BuildConfig.DEVICE_ENROLLMENT) "managed_auto_terminal_v1" else "auto_terminal_v1"
    fun supported(context: Context) = context.resources.getBoolean(R.bool.server_boot)
    private fun prefs(context: Context) = context.getSharedPreferences("runtime", Context.MODE_PRIVATE)

    fun enabled(context: Context) = supported(context) &&
        prefs(context).getBoolean(flag, false)

    // Input worker only. Browser Stop must not report success before the disk write.
    @android.annotation.SuppressLint("ApplySharedPref")
    fun stopWriter(context: Context): () -> Boolean {
        check(supported(context))
        val preferences = prefs(context.applicationContext)
        return { preferences.edit().putBoolean(flag, false).commit() }
    }

    fun set(context: Context, enabled: Boolean) {
        check(supported(context))
        prefs(context).edit().putBoolean(flag, enabled).apply()
    }
}

class RuntimeBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED ||
            !context.getSystemService(android.os.UserManager::class.java).isUserUnlocked ||
            !AlwaysOn.enabled(context) ||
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
