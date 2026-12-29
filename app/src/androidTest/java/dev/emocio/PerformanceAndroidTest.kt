package dev.emocio

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class PerformanceAndroidTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun texts(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun await(read: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            inst.runOnMainSync { ready = read() }
            if (ready) return
            SystemClock.sleep(100)
        }
        fail("Dashboard or performance readings did not appear")
    }

    @Test fun liveBatteryAndAllHistoryRangesInBothLanguages() {
        val context = inst.targetContext
        assertEquals("dev.emocio.uitest", context.packageName)
        val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
        val previous = prefs.getString("locale", null)
        try {
            for ((locale, title) in listOf("en" to "Performance history", "ka" to "წარმადობის ისტორია")) {
                prefs.edit().putString("locale", locale).apply()
                val screen = inst.startActivitySync(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                fun views() = texts(screen.window.decorView)
                fun present(res: Int) = views().any { it.text.startsWith(screen.getString(res)) }
                try {
                    await {
                        val reading = PerformanceMonitor.latest
                        reading?.level != null && reading.temperature != null &&
                            views().any { it.text == screen.getString(R.string.perf_percent, reading.level) } &&
                            views().any { it.text == screen.getString(R.string.check_temperature, reading.temperature / 10.0) } &&
                            present(R.string.perf_title)
                    }
                    inst.runOnMainSync {
                        assertTrue(present(R.string.home_storage) && present(R.string.home_memory))
                        assertTrue(views().single { it.text == title }.performClick())
                    }
                    await { present(R.string.perf_temperature) && !present(R.string.perf_wait) }
                    inst.runOnMainSync {
                        assertFalse(present(R.string.perf_error))
                        assertTrue(present(R.string.perf_cpu))
                        assertTrue(present(R.string.perf_battery))
                        for (id in listOf(R.string.perf_hour, R.string.perf_day, R.string.perf_week)) {
                            val tab = views().single { it.text == screen.getString(id) }
                            assertTrue(tab is Button && tab.performClick())
                            assertTrue(tab.isSelected)
                        }
                        assertTrue(views().single { it.text == screen.getString(R.string.home_menu) }.performClick())
                        assertTrue(present(R.string.home_title))
                        assertFalse(LocalRuntime.state.serviceActive)
                    }
                } finally {
                    inst.runOnMainSync { screen.finish() }
                    inst.waitForIdleSync()
                }
            }
        } finally {
            prefs.edit().putString("locale", previous).apply()
        }
    }
}
