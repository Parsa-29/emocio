package dev.emocio

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** Shared by the visible dashboard and the existing runtime service. No wakeups or extra service. */
internal object PerformanceMonitor {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val observers = mutableSetOf<(Reading) -> Unit>()
    private var app: Application? = null
    private var running = false
    private var pending = false
    private var lastWrite: Reading? = null // IO thread only
    private var lastCleanup = 0L
    var latest: Reading? = null
        private set
    private fun store(context: Context) = ReadingStore(File(context.noBackupFilesDir, "performance-v1.bin"))

    fun watch(application: Application, observer: (Reading) -> Unit) {
        observers.add(observer)
        app = application
        schedule()
    }

    fun unwatch(observer: (Reading) -> Unit) {
        observers.remove(observer)
        schedule()
    }

    fun service(application: Application, active: Boolean) {
        app = application
        running = active
        schedule()
    }

    private fun schedule() {
        main.removeCallbacks(tick)
        val active = running || observers.isNotEmpty()
        app?.let { ThermalGuard.listen(it, active) }
        if (active) main.post(tick)
        else latest = null
    }

    private val tick = object : Runnable {
        override fun run() {
            val context = app ?: return
            if (pending) return
            ThermalGuard.refresh(context)
            if (!running && observers.isEmpty()) return
            pending = true
            val guest = LocalRuntime.guestLoad()
            io.execute {
                val row = runCatching { DeviceReport.reading(context, guest) }.getOrNull()
                if (row != null) {
                    try {
                        val history = store(context)
                        if (row.time - lastCleanup !in 0 until 60 * MINUTE) {
                            history.read(row.time)
                            lastCleanup = row.time
                        }
                        val prev = lastWrite
                        if (prev == null || prev.time / MINUTE != row.time / MINUTE ||
                            prev.thermal != row.thermal || prev.agents != row.agents || prev.charging != row.charging) {
                            history.record(row)
                            lastWrite = row
                        }
                    } catch (_: IOException) {
                        // Low disk space must not interrupt a running guest or live readings.
                    }
                }
                main.post {
                    pending = false
                    if (!running && observers.isEmpty()) return@post
                    if (row != null) {
                        latest = row
                        observers.toList().forEach { it(row) }
                    }
                    main.removeCallbacks(this)
                    main.postDelayed(this, if (observers.isEmpty() && ThermalGuard.level == 0) MINUTE else 15_000L)
                }
            }
        }
    }

    fun history(context: Context, show: (List<Reading>?) -> Unit) {
        val application = context.applicationContext
        io.execute {
            val rows = try { store(application).read(System.currentTimeMillis()) } catch (_: IOException) { null }
            main.post { show(rows) }
        }
    }
}
