package dev.emocio

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Reopen with just the non-secret checkpoint. Never start a VM or submit a model command. */
class ResumeUiTest {
    @Test fun explicitResumeAndDashboardInBothLanguages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        assumeTrue(context.packageName == "dev.emocio.installerlab")
        val root = context.noBackupFilesDir.resolve("runtime").apply { mkdirs() }
        val journal = SetupJournal(root)
        check(!LocalRuntime.state.serviceActive && journal.pending() == null)
        val installed = LocalRuntime.installed(context)
        val prefs = context.getSharedPreferences("ui", 0)
        val original = prefs.getString("locale", null)
        fun labels(view: View): List<TextView> = when (view) {
            is TextView -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
            else -> emptyList()
        }
        try {
            journal.begin(installed)
            for (language in listOf("en", "ka")) {
                check(prefs.edit().putString("locale", language).commit())
                val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
                fun find(id: Int) = labels(activity.window.decorView).firstOrNull { it.text == activity.getString(id) }
                try {
                    val end = SystemClock.elapsedRealtime() + 30_000
                    var visible = false
                    while (!visible && SystemClock.elapsedRealtime() < end) {
                        inst.runOnMainSync {
                            visible = find(if (installed) R.string.resume_update else R.string.resume_install) is Button
                        }
                        if (!visible) SystemClock.sleep(100)
                    }
                    assertTrue("Explicit restart action in $language", visible)
                    inst.runOnMainSync {
                        assertEquals(language, activity.resources.configuration.locales[0].language)
                        activity.showRuntime(LocalState(LocalPhase.FAILED, detail = "access", terminal = true))
                        assertNull(find(R.string.local_retry))
                        activity.showRuntime(LocalState(LocalPhase.FAILED, detail = "access", terminal = true,
                            retryUpdate = true))
                        assertTrue("Retry update after access failure in $language", find(R.string.local_retry) is Button)
                        activity.showRuntime(LocalState(LocalPhase.READY, terminal = true, detail = "ok",
                            dashboard = AgentDashboard.parse("AC AGENTS 110 000")))
                        assertNotNull(find(R.string.dashboard_title))
                        assertNotNull(find(R.string.dashboard_setup))
                        assertNotNull(find(R.string.dashboard_check))
                        assertNotNull(find(R.string.dashboard_note))
                        assertFalse(LocalRuntime.state.serviceActive)
                    }
                } finally {
                    inst.runOnMainSync { activity.finish() }
                    inst.waitForIdleSync()
                }
            }
        } finally {
            prefs.edit().putString("locale", original).commit()
            journal.clear()
        }
    }
}
