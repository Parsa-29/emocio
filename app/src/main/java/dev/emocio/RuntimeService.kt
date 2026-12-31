package dev.emocio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.util.Locale

/** Non-sticky. Only the foreground UI or a previously approved terminal boot may start the service. */
class RuntimeService : Service() {
    private var status = ServiceStatus.INACTIVE
    private var observing = false
    private lateinit var cpu: PowerManager.WakeLock
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    // Live samples arrive every 20s. Renew only for a fresh busy guest.
    private val renew = object : Runnable {
        override fun run() {
            if (observing && status == ServiceStatus.WORKING && LocalRuntime.state.terminal) {
                if (LocalRuntime.guestLoad()?.busy == true) cpu.acquire(45_000L)
                else if (cpu.isHeld) cpu.release()
                main.postDelayed(this, 30_000L)
            }
        }
    }
    private lateinit var labels: Context
    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val config = Configuration(resources.configuration)
        getSharedPreferences("ui", MODE_PRIVATE).getString("locale", null)?.let {
            config.setLocale(Locale.forLanguageTag(it))
        }
        labels = createConfigurationContext(config)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, labels.getString(R.string.local_title),
            NotificationManager.IMPORTANCE_LOW))
        cpu = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "Emocio:LinuxWork").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == START || intent?.action == TERMINAL) {
            if (!observing) {
                update(LocalState(LocalPhase.INSTALLING))
                observing = true
                LocalRuntime.observe(::update)
                ThermalGuard.observe(::protect)
                PerformanceMonitor.service(application, true)
                LocalRuntime.startSession(applicationContext, intent.action == TERMINAL,
                    intent.getBooleanExtra("update", false))
                update(LocalRuntime.state)
            }
        } else if (intent?.action == STOP) {
            // A notification can outlive the process that posted it.
            LocalRuntime.stop(applicationContext)
            if (!observing) stopSelf(startId)
        } else if (!observing) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun protect(level: Int) {
        if (!observing) return
        LocalRuntime.protect(applicationContext, level)
        if (observing && canNotify()) manager.notify(ID, notification(status))
    }

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun update(state: LocalState) {
        val next = state.serviceStatus
        if (next == status) return
        val initial = status == ServiceStatus.INACTIVE
        status = next
        main.removeCallbacks(renew)
        if (state.terminal && next == ServiceStatus.WORKING) {
            cpu.acquire(45_000L)
            main.postDelayed(renew, 30_000L)
        } else if (state.needsCpu) {
            // Longest bounded guest command is a 16-minute device login. Never hold at idle.
            cpu.acquire(17 * 60_000L)
        } else if (cpu.isHeld) cpu.release()
        if (!state.serviceActive) {
            ThermalGuard.detach(::protect)
            LocalRuntime.detach(::update)
            observing = false
            PerformanceMonitor.service(application, false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val ongoing = notification(next)
        if (!initial) {
            if (canNotify()) {
                manager.notify(ID, ongoing)
            }
        } else if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, ongoing, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, ongoing)
        }
    }

    private fun notification(state: ServiceStatus): Notification {
        val text = when (ThermalGuard.level) {
            4 -> R.string.thermal_critical
            3 -> R.string.thermal_held
            2 -> R.string.thermal_restricted
            1 -> R.string.thermal_reduced
            else -> when (state) {
                ServiceStatus.STARTING -> R.string.local_booting
                ServiceStatus.STOPPING -> R.string.local_stopping
                ServiceStatus.WORKING -> R.string.service_working
                else -> if (LocalRuntime.state.terminal) R.string.shell_ready else R.string.service_ready
            }
        }
        val open = Intent.makeMainActivity(android.content.ComponentName(this, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.mark_mono)
            .setContentTitle(labels.getString(R.string.local_title))
            .setContentText(labels.getString(text))
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        if (Build.VERSION.SDK_INT >= 31)
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (state != ServiceStatus.STOPPING) {
            val action = Intent(this, RuntimeService::class.java).setAction(STOP)
            val stop = PendingIntent.getService(this, 1, action, PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, labels.getString(R.string.local_stop), stop).build())
        }
        return builder.build()
    }

    override fun onDestroy() {
        main.removeCallbacks(renew)
        if (observing) PerformanceMonitor.service(application, false)
        if (observing) {
            ThermalGuard.detach(::protect)
            LocalRuntime.detach(::update)
            LocalRuntime.stop(applicationContext, preservePreference = true)
        }
        if (cpu.isHeld) cpu.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "local_runtime"
        private const val ID = 36
        const val TERMINAL = "dev.emocio.START_TERMINAL"
        const val START = "dev.emocio.START_LINUX"
        private const val STOP = "dev.emocio.STOP_LINUX"
    }
}
