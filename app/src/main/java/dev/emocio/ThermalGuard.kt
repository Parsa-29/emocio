package dev.emocio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock

/** Main-thread owner. No alarm, service or wake lock of its own. */
internal object ThermalGuard {
    private fun prefs(context: Context) = context.getSharedPreferences("power-v1", Context.MODE_PRIVATE)
    fun mode(context: Context): PowerMode {
        val value = prefs(context).getString("mode", null)
        return PowerMode.entries.firstOrNull { it.name == value } ?: PowerMode.ECO
    }
    fun select(context: Context, mode: PowerMode) {
        prefs(context).edit().putString("mode", mode.name).apply()
    }

    private var policy: ThermalPolicy? = null
    private val observers = mutableSetOf<(Int) -> Unit>()
    @Volatile var level = 0
        private set
    fun observe(listener: (Int) -> Unit) { observers.add(listener) }
    fun detach(listener: (Int) -> Unit) { observers.remove(listener) }

    private var listening = false
    private var removeListener: (() -> Unit)? = null
    private var lastForecast = -30_000L
    private var forecast: Float? = null
    // The AVD reports synthetic near-throttling forecasts even when cold. Its
    // injectable platform status and battery broadcasts still exercise protection.
    private val virtual by lazy { DeviceCheck.isVirtual(Build.HARDWARE, Build.MODEL, Build.FINGERPRINT) }
    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (listening && intent.action == Intent.ACTION_BATTERY_CHANGED && !isInitialStickyBroadcast)
                refresh(context)
        }
    }

    fun listen(context: Context, active: Boolean) {
        if (active == listening) return
        listening = active
        if (!active) {
            runCatching { context.unregisterReceiver(battery) }
            runCatching { removeListener?.invoke() }
            removeListener = null
            policy?.interrupt()
            return
        }
        // Protected system broadcast. Register only while UI or runtime is active.
        runCatching { context.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            val listener = PowerManager.OnThermalStatusChangedListener { severity ->
                if (listening) refresh(context, severity)
            }
            power.addThermalStatusListener(listener)
            removeListener = { power.removeThermalStatusListener(listener) }
        }
        refresh(context)
    }

    fun refresh(context: Context, event: Int? = null): Int {
        val now = SystemClock.elapsedRealtime()
        val row = runCatching { DeviceReport.reading(context, null, 0L) }.getOrNull()
        if (Build.VERSION.SDK_INT >= 30 && !virtual && now - lastForecast >= 15_000L) {
            lastForecast = now
            forecast = runCatching { context.getSystemService(PowerManager::class.java).getThermalHeadroom(10) }.getOrNull()
        }
        val status = if (event == null) row?.thermal else maxOf(event, row?.thermal ?: 0)
        val rule = policy ?: ThermalPolicy(prefs(context).getInt("hold", 0),
            prefs(context).getInt("sources", 0)).also { policy = it }
        val required = rule.required
        val next = rule.sample(now, row?.temperature, status, forecast)
        if (next != level || required != rule.required) {
            level = next
            prefs(context).edit().putInt("hold", if (next >= 3) next else 0)
                .putInt("sources", rule.required).apply()
            observers.toList().forEach { it(next) }
        }
        return level
    }
}
