package dev.emocio

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ControlCenterAndroidTest {
    @Test fun journeyAndUpdateChoicesAreLocalAndBilingual() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(ctx.packageName in setOf("dev.emocio.uitest", "dev.emocio.onboardinglab"))
        val prefs = ctx.getSharedPreferences("ui", 0)
        val before = prefs.getString("locale", null)
        fun find(view: View, label: String): TextView? {
            if (view is TextView && view.text.toString() == label) return view
            if (view is ViewGroup) for (i in 0 until view.childCount)
                find(view.getChildAt(i), label)?.let { return it }
            return null
        }
        try {
            for (locale in listOf("ka", "en")) {
                check(prefs.edit().putString("locale", locale).commit())
                val activity = inst.startActivitySync(Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
                try {
                    fun text(id: Int) = find(activity.window.decorView, activity.getString(id))
                    fun await(id: Int) {
                        val deadline = SystemClock.elapsedRealtime() + 30000
                        while (SystemClock.elapsedRealtime() < deadline) {
                            var found = false
                            inst.runOnMainSync { found = text(id) != null }
                            if (found) return
                            SystemClock.sleep(100)
                        }
                        fail("Missing string " + activity.resources.getResourceEntryName(id))
                    }
                    await(if (BuildConfig.SELF_SERVICE) R.string.path_invite else R.string.shell_start)
                    inst.runOnMainSync {
                        assertEquals(locale, activity.resources.configuration.locales[0].language)
                        val dialog = activity.updates()
                        val content = dialog.window!!.decorView
                        for (id in listOf(R.string.app_update_check, R.string.update_runtime, R.string.home_claude))
                            assertNotNull(find(content, activity.getString(id)))
                        assertNull(find(content, activity.getString(R.string.update_claude)))
                        dialog.dismiss()
                        activity.showRuntime(LocalState(LocalPhase.READY, terminal = true,
                            dashboard = AgentDashboard.parse("AC AGENTS 100 100")))
                        if (BuildConfig.SELF_SERVICE) assertNotNull(text(R.string.path_connect))
                        assertNotNull(text(R.string.agent_manage))
                        assertNotNull(text(R.string.onboard_login_codex))
                        activity.showRuntime(LocalState(LocalPhase.READY, terminal = true,
                            dashboard = AgentDashboard.parse("AC AGENTS 110 100")))
                        if (BuildConfig.SELF_SERVICE) assertNotNull(text(R.string.path_work))
                        assertTrue(text(R.string.start)!!.performClick())
                    }
                    await(R.string.fix_title)
                    assertFalse(LocalRuntime.state.serviceActive)
                } finally {
                    inst.runOnMainSync { activity.finish() }
                    inst.waitForIdleSync()
                }
            }
        } finally {
            prefs.edit().putString("locale", before).commit()
        }
    }
}
