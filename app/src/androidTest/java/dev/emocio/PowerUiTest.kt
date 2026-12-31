package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class PowerUiTest {
    private fun texts(root: View): List<TextView> = when (root) {
        is TextView -> listOf(root)
        is ViewGroup -> (0 until root.childCount).flatMap { texts(root.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun profilesAndBatteryGuideInBothLanguages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        org.junit.Assume.assumeTrue(context.packageName == "dev.emocio.uitest")
        val prefs = context.getSharedPreferences("ui", 0)
        val originalLocale = prefs.getString("locale", null)
        val originalMode = ThermalGuard.mode(context)
        try {
            inst.runOnMainSync { ThermalGuard.select(context, PowerMode.ECO) }
            for ((locale, expected) in listOf("en" to PowerMode.ECO, "ka" to PowerMode.BALANCED)) {
                prefs.edit().putString("locale", locale).apply()
                val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
                try {
                    val home = activity.window.decorView
                    val deadline = SystemClock.elapsedRealtime() + 15000
                    var ready = false
                    while (!ready && SystemClock.elapsedRealtime() < deadline) {
                        inst.runOnMainSync { ready = texts(home).any { it.text == activity.getString(R.string.perf_title) } }
                        if (!ready) SystemClock.sleep(100)
                    }
                    inst.runOnMainSync {
                        assertTrue(ready)
                        assertEquals(locale, activity.resources.configuration.locales[0].language)
                        assertEquals(expected, ThermalGuard.mode(context))
                        val dialog = activity.powerSettings()
                        val labels = texts(dialog.window!!.decorView)
                        val choices = labels.filterIsInstance<RadioButton>()
                        assertEquals(3, choices.size)
                        assertTrue(choices[expected.ordinal].isChecked)
                        assertTrue(labels.any { it.text.contains("80%") })
                        val settings = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                        assertEquals(activity.getString(R.string.power_settings), settings.text.toString())
                        val next = if (locale == "en") PowerMode.BALANCED else PowerMode.PERFORMANCE
                        choices[next.ordinal].performClick()
                        assertTrue(choices[next.ordinal].isChecked)
                        assertEquals(next, ThermalGuard.mode(context))
                        dialog.dismiss()
                        val name = activity.resources.getStringArray(R.array.power_profiles)[next.ordinal]
                        assertTrue(texts(home).any { it.text.toString() == activity.getString(R.string.power_current, name) })
                        assertFalse(LocalRuntime.state.serviceActive)
                    }
                } finally {
                    inst.runOnMainSync { activity.finish() }
                    inst.waitForIdleSync()
                }
            }
        } finally {
            inst.runOnMainSync { ThermalGuard.select(context, originalMode) }
            prefs.edit().putString("locale", originalLocale).apply()
        }
    }
}
