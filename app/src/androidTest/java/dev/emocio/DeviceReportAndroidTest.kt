package dev.emocio

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class DeviceReportAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun find(view: View, text: String): TextView? {
        if (view is TextView && view.text.toString() == text) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            find(view.getChildAt(i), text)?.let { return it }
        }
        return null
    }

    @Test fun reportExposesOnlyEmulatorReadingsInEnglishAndGeorgian() {
        val context = instrumentation.targetContext
        assertEquals("dev.emocio.uitest", context.packageName)
        val report = DeviceReport.read(context)
        assertTrue(report.virtual)
        assertNull(report.target.blocker())
        assertTrue(requireNotNull(report.terminalStorage).fresh > requireNotNull(report.projectStorage).fresh)
        val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
        val original = prefs.getString("locale", null)
        try {
            for ((locale, heading) in listOf("en" to "Linux readiness", "ka" to "Linux-ის გასაშვებად")) {
                prefs.edit().putString("locale", locale).apply()
                val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                try {
                    var shown = false
                    val end = SystemClock.elapsedRealtime() + 5000L
                    while (!shown && SystemClock.elapsedRealtime() < end) {
                        instrumentation.runOnMainSync {
                            val root = activity.window.decorView
                            val title = find(root, activity.getString(R.string.local_title))
                            if (title != null) {
                                // The status tile is independent of the device report shortcut below.
                                var tile: View = title
                                while (!tile.isClickable && tile.parent is View) tile = tile.parent as View
                                assertTrue(tile.performClick())
                            }
                            shown = find(root, heading) != null &&
                                listOf(R.string.setup_guide, R.string.virtual_note, R.string.check_bench, R.string.check_power,
                                    R.string.check_storage).all { find(root, activity.getString(it)) != null }
                        }
                        if (!shown) SystemClock.sleep(50)
                    }
                    assertTrue("Missing device readings in $locale", shown)
                    instrumentation.runOnMainSync {
                        val guide = activity.setupGuide()
                        try {
                            val next = guide.getButton(AlertDialog.BUTTON_POSITIVE)
                            val back = guide.getButton(AlertDialog.BUTTON_NEUTRAL)
                            val message = guide.findViewById<TextView>(android.R.id.message)!!
                            assertTrue(message.text.startsWith(activity.getString(R.string.setup_position, 1)))
                            next.performClick()
                            assertTrue(message.text.contains("starter"))
                            next.performClick()
                            val launch = if (BuildConfig.RUNTIME_BASE.isNotEmpty() && !LocalRuntime.installed(context))
                                R.string.installer_setup else R.string.shell_start
                            assertEquals(activity.getString(launch), next.text.toString())
                            back.performClick()
                            assertTrue(message.text.startsWith(activity.getString(R.string.setup_position, 2)))
                            assertFalse(LocalRuntime.state.serviceActive)
                        } finally {
                            guide.dismiss()
                        }
                        val root = activity.window.decorView
                        assertTrue(requireNotNull(find(root, activity.getString(R.string.home_menu))).performClick())
                        assertNotNull(find(root, activity.getString(R.string.home_title)))
                    }
                } finally {
                    instrumentation.runOnMainSync { activity.finish() }
                    instrumentation.waitForIdleSync()
                }
            }
        } finally {
            prefs.edit().putString("locale", original).apply()
        }
    }
}
